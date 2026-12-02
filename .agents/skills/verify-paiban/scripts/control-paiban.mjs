#!/usr/bin/env node
/**
 * control-paiban.mjs — Reusable end-to-end verification harness for Paiban (排课系统).
 *
 * Commands:
 *   launch  [--repo-root <path>] [--run-id <id>] [--backend-port <p>] [--frontend-port <p>] [--rebuild] [--timeout <sec>]
 *   doctor  [--repo-root <path>] [--run-id <id>] [--json]
 *   drive   <feature> [--repo-root <path>] [--run-id <id>] [--headed]
 *   spec    <e2e-spec-path> [--repo-root <path>] [--run-id <id>] [-- <extra playwright args>]
 *   cleanup [--repo-root <path>] [--run-id <id>] [--all]
 *   lint-docs [--repo-root <path>]
 *
 * Isolation & safety guarantees:
 * - Never touches ports 8080 / 5173 unless explicitly requested; defaults to free ports >= 28180 / 25273.
 * - Uses an isolated in-memory H2 database (e2e profile) seeded cleanly from Flyway V1..V66 + IdentityDataInitializer.
 * - Tracks exact spawned PIDs in a per-run scratch directory under os.tmpdir(); cleanup kills only those PIDs.
 * - Writes proof artifacts (screenshots, ARIA snapshots, API verifications, console/network logs) to
 *   test-results/verify-paiban/<runId>/ which is gitignored and NEVER removed by cleanup.
 */

import fs from 'node:fs'
import net from 'node:net'
import os from 'node:os'
import path from 'node:path'
import { execFileSync, spawn, spawnSync } from 'node:child_process'
import { createRequire } from 'node:module'
import { fileURLToPath } from 'node:url'

const __filename = fileURLToPath(import.meta.url)
const __dirname = path.dirname(__filename)
const SCRIPT_REPO_ROOT = path.resolve(__dirname, '../../../..')

let REPO_ROOT = SCRIPT_REPO_ROOT
let BACKEND_DIR = ''
let FRONTEND_DIR = ''
let TOOLS_DIR = ''
let JAR_PATH = ''
let VITE_BIN = ''
let EVIDENCE_BASE = ''

function isPaibanRepoRoot(dir) {
  return (
    Boolean(dir) &&
    fs.existsSync(path.join(dir, 'backend', 'pom.xml')) &&
    fs.existsSync(path.join(dir, 'frontend', 'package.json'))
  )
}

function resolveRepoRoot(flags) {
  const explicit =
    typeof flags['repo-root'] === 'string'
      ? flags['repo-root']
      : process.env.PAIBAN_REPO_ROOT
  if (explicit) {
    const resolved = path.resolve(explicit)
    if (!isPaibanRepoRoot(resolved)) {
      throw new Error(`Invalid --repo-root (missing backend/pom.xml or frontend/package.json): ${resolved}`)
    }
    return resolved
  }
  try {
    const top = execFileSync('git', ['rev-parse', '--show-toplevel'], {
      cwd: process.cwd(),
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    }).trim()
    if (isPaibanRepoRoot(top)) return path.resolve(top)
  } catch {
    // not inside a git worktree; fall back to script location
  }
  return SCRIPT_REPO_ROOT
}

function setRepoRoot(repoRoot) {
  REPO_ROOT = path.resolve(repoRoot)
  BACKEND_DIR = path.join(REPO_ROOT, 'backend')
  FRONTEND_DIR = path.join(REPO_ROOT, 'frontend')
  TOOLS_DIR = path.join(REPO_ROOT, '.tools')
  JAR_PATH = path.join(BACKEND_DIR, 'target', 'paiban-backend-0.1.0-SNAPSHOT.jar')
  VITE_BIN = path.join(FRONTEND_DIR, 'node_modules', 'vite', 'bin', 'vite.js')
  EVIDENCE_BASE = path.join(REPO_ROOT, 'test-results', 'verify-paiban')
}

setRepoRoot(SCRIPT_REPO_ROOT)

const LATEST_POINTER = path.join(os.tmpdir(), 'paiban-verify-latest.json')
const SCRATCH_PREFIX = 'paiban-verify-'

const TOUR_KEYS = ['paiban.tour.seen', 'paiban.tour.advanced']

// ---------------------------------------------------------------------------
// CLI argument parsing & utilities
// ---------------------------------------------------------------------------

function usage() {
  console.log(`Usage: node .agents/skills/verify-paiban/scripts/control-paiban.mjs <command> [options]

Commands:
  launch  [--repo-root <path>] [--run-id <id>] [--backend-port <p>] [--frontend-port <p>] [--rebuild] [--timeout <sec>]
  doctor  [--repo-root <path>] [--run-id <id>] [--json]
  drive   <feature> [--repo-root <path>] [--run-id <id>] [--headed]
          Features: scheduling-and-publish | rules-and-groups | substitution-workbench | manual-import-and-recipes | smoke-all
  spec    <e2e-spec-path> [--repo-root <path>] [--run-id <id>] [-- <extra playwright args>]
  cleanup [--repo-root <path>] [--run-id <id>] [--all]
  lint-docs [--repo-root <path>]
`)
}

function parseArgs(argv) {
  const positionals = []
  const flags = {}
  let passthrough = []
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i]
    if (arg === '--') {
      passthrough = argv.slice(i + 1)
      break
    }
    if (arg.startsWith('--')) {
      const eq = arg.indexOf('=')
      if (eq !== -1) {
        flags[arg.slice(2, eq)] = arg.slice(eq + 1)
      } else {
        const key = arg.slice(2)
        const next = argv[i + 1]
        if (next && !next.startsWith('--')) {
          flags[key] = next
          i += 1
        } else {
          flags[key] = true
        }
      }
    } else {
      positionals.push(arg)
    }
  }
  return { positionals, flags, passthrough }
}

function defaultRunId() {
  const now = new Date()
  const pad = (n) => String(n).padStart(2, '0')
  const stamp = [
    now.getFullYear(),
    pad(now.getMonth() + 1),
    pad(now.getDate()),
    '-',
    pad(now.getHours()),
    pad(now.getMinutes()),
    pad(now.getSeconds()),
  ].join('')
  const rand = Math.random().toString(16).slice(2, 6)
  return `${stamp}-${rand}`
}

function scratchDirFor(runId) {
  return path.join(os.tmpdir(), `${SCRATCH_PREFIX}${runId}`)
}

function statePathFor(runId) {
  return path.join(scratchDirFor(runId), 'state.json')
}

function resolveRunState(runIdFlag) {
  if (runIdFlag) {
    const p = statePathFor(runIdFlag)
    if (!fs.existsSync(p)) {
      throw new Error(`No verification run found for --run-id=${runIdFlag} (missing ${p})`)
    }
    return JSON.parse(fs.readFileSync(p, 'utf8'))
  }
  if (!fs.existsSync(LATEST_POINTER)) {
    throw new Error('No active verification run found. Run `launch` first.')
  }
  const pointer = JSON.parse(fs.readFileSync(LATEST_POINTER, 'utf8'))
  if (!pointer.statePath || !fs.existsSync(pointer.statePath)) {
    throw new Error(`Latest verification state missing (${pointer.statePath}). Run \`launch\` first.`)
  }
  return JSON.parse(fs.readFileSync(pointer.statePath, 'utf8'))
}

function gitHead() {
  try {
    return execFileSync('git', ['rev-parse', '--short', 'HEAD'], {
      cwd: REPO_ROOT,
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    }).trim()
  } catch {
    return 'unknown'
  }
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms))
}

function isPortListening(port) {
  return new Promise((resolve) => {
    const socket = net.createConnection({ host: '127.0.0.1', port })
    socket.setTimeout(500)
    socket.once('connect', () => {
      socket.destroy()
      resolve(true)
    })
    socket.once('timeout', () => {
      socket.destroy()
      resolve(false)
    })
    socket.once('error', () => {
      socket.destroy()
      resolve(false)
    })
  })
}

async function findFreePort(startPort, avoid = new Set()) {
  for (let p = startPort; p < startPort + 200; p += 1) {
    if (avoid.has(p)) continue
    // eslint-disable-next-line no-await-in-loop
    const busy = await isPortListening(p)
    if (!busy) return p
  }
  throw new Error(`No free port found starting at ${startPort}`)
}

function isPidAlive(pid) {
  if (!pid || typeof pid !== 'number') return false
  try {
    process.kill(pid, 0)
    return true
  } catch {
    return false
  }
}

function killPidTree(pid) {
  if (!pid || typeof pid !== 'number') return
  if (!isPidAlive(pid)) return
  if (process.platform === 'win32') {
    spawnSync('taskkill', ['/PID', String(pid), '/T', '/F'], {
      stdio: 'ignore',
      windowsHide: true,
    })
    return
  }
  try {
    process.kill(-pid, 'SIGTERM')
  } catch {
    try {
      process.kill(pid, 'SIGTERM')
    } catch {
      // already gone
    }
  }
}

function findLocalJdk() {
  if (fs.existsSync(TOOLS_DIR)) {
    const jdkEntry = fs.readdirSync(TOOLS_DIR).find((entry) => entry.startsWith('jdk-'))
    if (jdkEntry) return path.join(TOOLS_DIR, jdkEntry)
  }
  return process.env.JAVA_HOME || ''
}

function javaBin(jdkHome) {
  const exe = process.platform === 'win32' ? 'java.exe' : 'java'
  if (jdkHome) {
    const candidate = path.join(jdkHome, 'bin', exe)
    if (fs.existsSync(candidate)) return candidate
  }
  return exe
}

function newestMtimeMs(dirOrFile) {
  if (!fs.existsSync(dirOrFile)) return 0
  const stat = fs.statSync(dirOrFile)
  if (!stat.isDirectory()) return stat.mtimeMs
  let newest = stat.mtimeMs
  for (const entry of fs.readdirSync(dirOrFile, { withFileTypes: true })) {
    const full = path.join(dirOrFile, entry.name)
    const t = entry.isDirectory() ? newestMtimeMs(full) : fs.statSync(full).mtimeMs
    if (t > newest) newest = t
  }
  return newest
}

function isBackendJarStale() {
  if (!fs.existsSync(JAR_PATH)) return true
  const jarMtime = fs.statSync(JAR_PATH).mtimeMs
  const srcMtime = Math.max(
    newestMtimeMs(path.join(BACKEND_DIR, 'src', 'main')),
    newestMtimeMs(path.join(BACKEND_DIR, 'pom.xml')),
  )
  return srcMtime > jarMtime
}

function buildBackendJar(jdkHome) {
  console.log('[launch] Building backend JAR (mvnw -B -DskipTests package)...')
  const env = { ...process.env }
  if (jdkHome) {
    env.JAVA_HOME = jdkHome
    env.PATH = `${path.join(jdkHome, 'bin')}${path.delimiter}${env.PATH || ''}`
  }
  const m2Home = path.join(TOOLS_DIR, 'm2home')
  const m2Repo = path.join(TOOLS_DIR, 'm2repo')
  const settings = path.join(TOOLS_DIR, 'maven-settings.xml')
  if (fs.existsSync(m2Home)) env.MAVEN_USER_HOME = m2Home
  const args = ['-B', '-DskipTests', 'package']
  if (fs.existsSync(settings) && fs.existsSync(m2Repo)) {
    args.unshift(`-Dmaven.repo.local=${m2Repo}`)
    args.unshift(settings)
    args.unshift('-s')
  }
  const isWin = process.platform === 'win32'
  const cmd = isWin ? 'cmd.exe' : './mvnw'
  const cmdArgs = isWin ? ['/c', 'mvnw.cmd', ...args] : args
  const res = spawnSync(cmd, cmdArgs, {
    cwd: BACKEND_DIR,
    env,
    stdio: 'inherit',
    windowsHide: true,
  })
  if (res.status !== 0) {
    throw new Error(`Backend build failed with exit code ${res.status}`)
  }
  if (!fs.existsSync(JAR_PATH)) {
    throw new Error(`Expected JAR not found after build: ${JAR_PATH}`)
  }
}

async function httpJson(url, options = {}) {
  const res = await fetch(url, options)
  const text = await res.text()
  let body = null
  try {
    body = text ? JSON.parse(text) : null
  } catch {
    body = text
  }
  return { ok: res.ok, status: res.status, body, headers: res.headers }
}

async function apiLoginFetch(apiBase, username = 'admin', password = 'admin123') {
  const res = await httpJson(`${apiBase}/auth/login`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username, password }),
  })
  if (!res.ok || !res.body?.token) {
    throw new Error(`Login failed (${res.status}): ${JSON.stringify(res.body)}`)
  }
  return res.body.token
}

async function apiFetch(apiBase, token, method, route, data, params) {
  const url = new URL(`${apiBase}${route}`)
  if (params) {
    for (const [k, v] of Object.entries(params)) {
      if (v !== undefined && v !== null) url.searchParams.set(k, String(v))
    }
  }
  const headers = { Authorization: `Bearer ${token}` }
  const init = { method: method.toUpperCase(), headers }
  if (data !== undefined) {
    headers['Content-Type'] = 'application/json'
    init.body = JSON.stringify(data)
  }
  const res = await httpJson(url.toString(), init)
  if (!res.ok) {
    throw new Error(`${method.toUpperCase()} ${route} -> ${res.status} ${JSON.stringify(res.body)}`)
  }
  return res.body
}

function isoDate(date) {
  const y = date.getFullYear()
  const m = String(date.getMonth() + 1).padStart(2, '0')
  const d = String(date.getDate()).padStart(2, '0')
  return `${y}-${m}-${d}`
}

function nextMonday() {
  const today = new Date()
  const monday = new Date(today.getFullYear(), today.getMonth(), today.getDate())
  monday.setDate(monday.getDate() + ((8 - monday.getDay()) % 7 || 7))
  return monday
}

function shiftDate(date, days) {
  const d = new Date(date.getFullYear(), date.getMonth(), date.getDate())
  d.setDate(d.getDate() + days)
  return d
}

// ---------------------------------------------------------------------------
// Command: launch
// ---------------------------------------------------------------------------

async function cmdLaunch(flags) {
  const runId = typeof flags['run-id'] === 'string' ? flags['run-id'] : defaultRunId()
  const timeoutSec = Number(flags.timeout || 150)
  const rebuild = Boolean(flags.rebuild)

  const backendPort = flags['backend-port']
    ? Number(flags['backend-port'])
    : await findFreePort(28180)
  const frontendPort = flags['frontend-port']
    ? Number(flags['frontend-port'])
    : await findFreePort(25273, new Set([backendPort]))

  if (await isPortListening(backendPort)) {
    throw new Error(
      `Backend port ${backendPort} is already in use. Refusing to hijack an existing server.`,
    )
  }
  if (await isPortListening(frontendPort)) {
    throw new Error(
      `Frontend port ${frontendPort} is already in use. Refusing to hijack an existing server.`,
    )
  }
  if (!fs.existsSync(VITE_BIN)) {
    throw new Error(`Vite binary missing (${VITE_BIN}). Run \`npm install\` in frontend/ first.`)
  }

  const jdkHome = findLocalJdk()
  if (rebuild || isBackendJarStale()) {
    buildBackendJar(jdkHome)
  }

  const scratchDir = scratchDirFor(runId)
  const evidenceDir = path.join(EVIDENCE_BASE, runId)
  fs.mkdirSync(scratchDir, { recursive: true })
  fs.mkdirSync(evidenceDir, { recursive: true })

  // Drop stale Vite dep cache so esbuild never crashes mid-run (matches scripts/e2e.sh).
  const viteCache = path.join(FRONTEND_DIR, 'node_modules', '.vite')
  if (fs.existsSync(viteCache)) {
    fs.rmSync(viteCache, { recursive: true, force: true })
  }

  const backendUrl = `http://127.0.0.1:${backendPort}`
  const frontendUrl = `http://127.0.0.1:${frontendPort}`
  const dbName = `paiban_verify_${runId.replace(/[^a-zA-Z0-9_]/g, '_')}`
  const dbUrl = `jdbc:h2:mem:${dbName};MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1`

  const backendOutPath = path.join(scratchDir, 'backend.out.log')
  const backendErrPath = path.join(scratchDir, 'backend.err.log')
  const frontendOutPath = path.join(scratchDir, 'frontend.out.log')
  const frontendErrPath = path.join(scratchDir, 'frontend.err.log')

  const backendOutFd = fs.openSync(backendOutPath, 'w')
  const backendErrFd = fs.openSync(backendErrPath, 'w')
  const frontendOutFd = fs.openSync(frontendOutPath, 'w')
  const frontendErrFd = fs.openSync(frontendErrPath, 'w')

  let backendChild = null
  let frontendChild = null

  try {
    const javaExe = javaBin(jdkHome)
    console.log(`[launch] Starting backend (${backendUrl}, db=${dbName})...`)
    backendChild = spawn(
      javaExe,
      [
        '-jar',
        JAR_PATH,
        '--spring.profiles.active=e2e',
        `--server.port=${backendPort}`,
        `--spring.datasource.url=${dbUrl}`,
        `--paiban.cors.allowed-origins=${frontendUrl}`,
      ],
      {
        cwd: BACKEND_DIR,
        detached: true,
        stdio: ['ignore', backendOutFd, backendErrFd],
        windowsHide: true,
        env: {
          ...process.env,
          ...(jdkHome ? { JAVA_HOME: jdkHome } : {}),
        },
      },
    )
    backendChild.unref()

    console.log(`[launch] Starting frontend (${frontendUrl} -> ${backendUrl})...`)
    frontendChild = spawn(
      process.execPath,
      [VITE_BIN, '--host', '127.0.0.1', '--port', String(frontendPort), '--strictPort'],
      {
        cwd: FRONTEND_DIR,
        detached: true,
        stdio: ['ignore', frontendOutFd, frontendErrFd],
        windowsHide: true,
        env: {
          ...process.env,
          PAIBAN_DEV_PORT: String(frontendPort),
          PAIBAN_API_TARGET: backendUrl,
        },
      },
    )
    frontendChild.unref()

    fs.closeSync(backendOutFd)
    fs.closeSync(backendErrFd)
    fs.closeSync(frontendOutFd)
    fs.closeSync(frontendErrFd)

    const deadline = Date.now() + timeoutSec * 1000
    let backendReady = false
    let authReady = false
    let frontendReady = false

    while (Date.now() < deadline) {
      if (!isPidAlive(backendChild.pid)) {
        const tail = fs.readFileSync(backendErrPath, 'utf8').slice(-1500)
        throw new Error(`Backend exited prematurely.\n--- backend.err.log ---\n${tail}`)
      }
      if (!isPidAlive(frontendChild.pid)) {
        const tail = fs.readFileSync(frontendErrPath, 'utf8').slice(-1500)
        throw new Error(`Frontend exited prematurely.\n--- frontend.err.log ---\n${tail}`)
      }

      if (!backendReady) {
        try {
          const h = await httpJson(`${backendUrl}/api/health`)
          if (h.ok && h.body?.status === 'UP' && h.body?.application === 'paiban') {
            backendReady = true
          }
        } catch {
          // still booting
        }
      }

      if (backendReady && !authReady) {
        try {
          const token = await apiLoginFetch(`${backendUrl}/api`)
          if (token) authReady = true
        } catch {
          // IdentityDataInitializer may still be finishing
        }
      }

      if (authReady && !frontendReady) {
        try {
          const page = await fetch(frontendUrl)
          const proxyHealth = await httpJson(`${frontendUrl}/api/health`)
          if (page.ok && proxyHealth.ok && proxyHealth.body?.status === 'UP') {
            frontendReady = true
            break
          }
        } catch {
          // vite still booting
        }
      }

      await sleep(750)
    }

    if (!backendReady || !authReady || !frontendReady) {
      throw new Error(
        `Launch timed out after ${timeoutSec}s (backendReady=${backendReady}, authReady=${authReady}, frontendReady=${frontendReady}). Check logs in ${scratchDir}`,
      )
    }

    const state = {
      runId,
      repoRoot: REPO_ROOT,
      startedAt: new Date().toISOString(),
      gitHead: gitHead(),
      jarMtimeMs: fs.statSync(JAR_PATH).mtimeMs,
      backendPid: backendChild.pid,
      frontendPid: frontendChild.pid,
      backendPort,
      frontendPort,
      backendUrl,
      frontendUrl,
      apiUrl: `${backendUrl}/api`,
      dbUrl,
      scratchDir,
      evidenceDir,
      logs: {
        backendOut: backendOutPath,
        backendErr: backendErrPath,
        frontendOut: frontendOutPath,
        frontendErr: frontendErrPath,
      },
    }

    const statePath = statePathFor(runId)
    fs.writeFileSync(statePath, JSON.stringify(state, null, 2))
    fs.writeFileSync(LATEST_POINTER, JSON.stringify({ runId, statePath }, null, 2))

    console.log(JSON.stringify(state, null, 2))
  } catch (err) {
    if (backendChild?.pid) killPidTree(backendChild.pid)
    if (frontendChild?.pid) killPidTree(frontendChild.pid)
    throw err
  }
}

// ---------------------------------------------------------------------------
// Command: doctor
// ---------------------------------------------------------------------------

async function cmdDoctor(flags) {
  const state = resolveRunState(typeof flags['run-id'] === 'string' ? flags['run-id'] : undefined)
  if (!flags['repo-root'] && state.repoRoot && isPaibanRepoRoot(state.repoRoot)) {
    setRepoRoot(state.repoRoot)
  }
  const checks = []

  const backendAlive = isPidAlive(state.backendPid)
  checks.push({
    name: 'backend_process',
    ok: backendAlive,
    detail: `pid=${state.backendPid}`,
  })

  const frontendAlive = isPidAlive(state.frontendPid)
  checks.push({
    name: 'frontend_process',
    ok: frontendAlive,
    detail: `pid=${state.frontendPid}`,
  })

  let backendHealthOk = false
  let backendHealthDetail = ''
  try {
    const h = await httpJson(`${state.backendUrl}/api/health`)
    backendHealthOk = h.ok && h.body?.status === 'UP' && h.body?.application === 'paiban'
    backendHealthDetail = `${h.status} ${JSON.stringify(h.body)}`
  } catch (e) {
    backendHealthDetail = String(e.message || e)
  }
  checks.push({ name: 'backend_health', ok: backendHealthOk, detail: backendHealthDetail })

  let proxyHealthOk = false
  let proxyHealthDetail = ''
  try {
    const h = await httpJson(`${state.frontendUrl}/api/health`)
    proxyHealthOk = h.ok && h.body?.status === 'UP'
    proxyHealthDetail = `${h.status} ${JSON.stringify(h.body)}`
  } catch (e) {
    proxyHealthDetail = String(e.message || e)
  }
  checks.push({ name: 'frontend_proxy_health', ok: proxyHealthOk, detail: proxyHealthDetail })

  let authOk = false
  let authDetail = ''
  try {
    const token = await apiLoginFetch(state.apiUrl)
    const me = await apiFetch(state.apiUrl, token, 'get', '/auth/me')
    authOk = me?.username === 'admin' && Array.isArray(me?.permissions) && me.permissions.length >= 20
    authDetail = `user=${me?.username}, permissions=${me?.permissions?.length ?? 0}`
  } catch (e) {
    authDetail = String(e.message || e)
  }
  checks.push({ name: 'auth_bootstrap', ok: authOk, detail: authDetail })

  const currentHead = gitHead()
  const headMatch = currentHead === state.gitHead
  checks.push({
    name: 'git_revision',
    ok: headMatch,
    detail: `running=${state.gitHead}, checkout=${currentHead}`,
  })

  const jarFresh = !isBackendJarStale()
  checks.push({
    name: 'backend_build_fresh',
    ok: jarFresh,
    detail: jarFresh ? 'JAR matches backend/src' : 'backend/src modified after JAR build (re-launch with --rebuild)',
  })

  const allOk = checks.every((c) => c.ok)
  const report = {
    ok: allOk,
    runId: state.runId,
    frontendUrl: state.frontendUrl,
    backendUrl: state.backendUrl,
    evidenceDir: state.evidenceDir,
    checks,
  }

  if (flags.json) {
    console.log(JSON.stringify(report, null, 2))
  } else {
    console.log(`=== verify-paiban doctor (runId=${state.runId}) ===`)
    console.log(`Frontend: ${state.frontendUrl} | Backend: ${state.backendUrl}`)
    console.log(`Evidence: ${state.evidenceDir}`)
    for (const c of checks) {
      console.log(`  [${c.ok ? 'OK' : 'FAIL'}] ${c.name}: ${c.detail}`)
    }
    console.log(`Result: ${allOk ? 'HEALTHY' : 'UNHEALTHY'}`)
  }

  if (!allOk) process.exit(1)
}

// ---------------------------------------------------------------------------
// Playwright Browser Driver Helpers
// ---------------------------------------------------------------------------

function loadPlaywright() {
  const require = createRequire(import.meta.url)
  return require(path.join(FRONTEND_DIR, 'node_modules', 'playwright-core'))
}

async function uiLogin(page, baseUrl, username = 'admin', password = 'admin123') {
  await page.addInitScript((keys) => {
    for (const key of keys) localStorage.setItem(key, '1')
  }, TOUR_KEYS)
  await page.goto(`${baseUrl}/login`, { waitUntil: 'networkidle' })
  await page.getByPlaceholder('请输入用户名').fill(username)
  await page.getByPlaceholder('请输入密码').fill(password)
  await page.getByRole('button', { name: '登录' }).click()
  await page.waitForURL((url) => !url.pathname.startsWith('/login'), { timeout: 20_000 })
}

async function pickElOption(scope, testId, text) {
  const page = scope.page()
  const select = scope.getByTestId(testId)
  await select.click()
  const dropdown = page.locator('.el-select-dropdown:visible').last()
  const input = select.locator('input')
  if (await input.isEditable().catch(() => false)) {
    await input.fill(text)
    const filtered = dropdown.getByText(text, { exact: true }).first()
    await filtered.waitFor({ state: 'visible', timeout: 15_000 })
    await page.keyboard.press('ArrowDown')
    await page.keyboard.press('Enter')
    await dropdown.waitFor({ state: 'hidden', timeout: 10_000 }).catch(() => {})
    return
  }
  const option = dropdown.getByText(text, { exact: true }).first()
  await option.waitFor({ state: 'visible', timeout: 15_000 })
  await option.evaluate((el) => el.click())
}

async function captureStep(page, outDir, prefix, note) {
  const pngPath = path.join(outDir, `${prefix}.png`)
  const ariaPath = path.join(outDir, `${prefix}.aria.txt`)
  await page.screenshot({ path: pngPath, fullPage: true })
  let aria = ''
  try {
    aria = await page.locator('body').ariaSnapshot()
  } catch (e) {
    aria = `ariaSnapshot unavailable: ${e.message}`
  }
  fs.writeFileSync(ariaPath, aria, 'utf8')
  return {
    step: prefix,
    note,
    url: page.url(),
    screenshot: path.relative(REPO_ROOT, pngPath),
    ariaSnapshot: path.relative(REPO_ROOT, ariaPath),
    capturedAt: new Date().toISOString(),
  }
}

function assert(condition, message) {
  if (!condition) {
    throw new Error(`Assertion failed: ${message}`)
  }
}

// ---------------------------------------------------------------------------
// Feature Journeys
// ---------------------------------------------------------------------------

async function driveSchedulingAndPublish(state, page, outDir) {
  const api = state.apiUrl
  const token = await apiLoginFetch(api)
  const suffix = Math.random().toString(36).slice(2, 7)
  const monday = nextMonday()
  const end = shiftDate(monday, 140)

  const steps = []

  // Seed a minimal solvable school through public APIs (same path as foundation management).
  const semester = await apiFetch(api, token, 'post', '/semesters', {
    name: `实测学期-${suffix}`,
    startDate: isoDate(monday),
    endDate: isoDate(end),
  })
  await apiFetch(api, token, 'post', `/semesters/${semester.id}/set-current`)
  await apiFetch(api, token, 'post', `/semesters/${semester.id}/periods/default`, {
    periodCount: 8,
    days: [1, 2, 3, 4, 5],
  })
  const grade = await apiFetch(api, token, 'post', `/grades?semesterId=${semester.id}`, {
    name: `高一${suffix}`,
    sortOrder: 1,
  })
  const adminClass = await apiFetch(api, token, 'post', `/classes?semesterId=${semester.id}`, {
    gradeId: grade.id,
    name: `高一1班${suffix}`,
    studentCount: 45,
  })
  const teacherA = await apiFetch(api, token, 'post', '/teachers', {
    name: `张老师${suffix}`,
    employeeNo: `V1-${suffix}`,
    subject: '数学',
  })
  const teacherB = await apiFetch(api, token, 'post', '/teachers', {
    name: `李老师${suffix}`,
    employeeNo: `V2-${suffix}`,
    subject: '语文',
  })
  const courseA = await apiFetch(api, token, 'post', '/courses', {
    name: `数学${suffix}`,
    subject: '数学',
    allowConsecutive: false,
  })
  const courseB = await apiFetch(api, token, 'post', '/courses', {
    name: `语文${suffix}`,
    subject: '语文',
    allowConsecutive: false,
  })
  await apiFetch(api, token, 'post', '/assignments', {
    classId: adminClass.id,
    courseId: courseA.id,
    teacherId: teacherA.id,
    weeklyLessons: 3,
  })
  await apiFetch(api, token, 'post', '/assignments', {
    classId: adminClass.id,
    courseId: courseB.id,
    teacherId: teacherB.id,
    weeklyLessons: 3,
  })

  // 1. Login via real form
  await uiLogin(page, state.frontendUrl, 'admin', 'admin123')
  await page.goto(`${state.frontendUrl}/workbench`, { waitUntil: 'networkidle' })
  steps.push(await captureStep(page, outDir, '01-workbench-before-solve', 'Logged in and opened 课表工作台'))

  // 2. Trigger auto-scheduling through UI button
  await page.getByRole('button', { name: '开始排课' }).click()
  await page.getByText('已完成').first().waitFor({ state: 'visible', timeout: 120_000 })
  steps.push(await captureStep(page, outDir, '02-solve-completed', 'Auto-scheduling job completed'))

  // 3. Open draft and verify 0 publish blockers
  await page.getByRole('button', { name: '打开草稿' }).first().click()
  await page.waitForURL(/\/workbench\/drafts\/\d+/, { timeout: 20_000 })
  await page.locator('.lesson').first().waitFor({ state: 'visible', timeout: 20_000 })
  const draftId = Number(page.url().match(/\/workbench\/drafts\/(\d+)/)?.[1])
  assert(Number.isFinite(draftId) && draftId > 0, `Could not parse draftId from ${page.url()}`)

  const blockerCount = await page.getByTestId('publish-blockers').count()
  assert(blockerCount === 0, `Expected 0 publish blockers, found ${blockerCount}`)
  const validation = await apiFetch(api, token, 'get', `/timetable-drafts/${draftId}/validation`)
  assert(validation.publishable === true, `Draft ${draftId} not publishable: ${JSON.stringify(validation)}`)
  assert(validation.hardConflicts === 0, `Expected 0 hardConflicts, got ${validation.hardConflicts}`)
  steps.push(await captureStep(page, outDir, '03-draft-ready', `Draft ${draftId} ready with 0 hard conflicts`))

  // 4. Publish draft through UI
  await page.getByRole('button', { name: '发布课表' }).click()
  await page.getByRole('button', { name: '确定' }).click()
  await page.locator('.el-message').filter({ hasText: /课表已发布/ }).first().waitFor({
    state: 'visible',
    timeout: 30_000,
  })
  steps.push(await captureStep(page, outDir, '04-draft-published', `Draft ${draftId} published`))

  // 5. Verify in published timetable view (class / teacher / school) + independent API check + PDF export
  await page.goto(`${state.frontendUrl}/workbench/timetable`, { waitUntil: 'networkidle' })
  await page.locator('.lesson').first().waitFor({ state: 'visible', timeout: 20_000 })
  const renderedLessons = await page.locator('.grid .lesson').count()
  assert(renderedLessons === 6, `Expected 6 rendered lessons in class timetable, got ${renderedLessons}`)
  steps.push(await captureStep(page, outDir, '05-timetable-class-view', 'Published class timetable view (6 lessons)'))

  // Switch to school view to verify virtualized table renders
  await page.getByText('全校', { exact: true }).click()
  await page.locator('.el-table-v2').waitFor({ state: 'visible', timeout: 15_000 })
  steps.push(await captureStep(page, outDir, '06-timetable-school-view', 'Published school-wide timetable view'))

  // Independent read-only API proof + PDF binary proof
  const publishInfo = await apiFetch(api, token, 'get', '/timetable/publish-info')
  assert(publishInfo.published === true && publishInfo.status === 'ACTIVE', `Unexpected publishInfo: ${JSON.stringify(publishInfo)}`)
  const entries = await apiFetch(api, token, 'get', `/timetable/class/${adminClass.id}`, undefined, { view: 'baseline' })
  assert(entries.length === 6, `Expected 6 published baseline entries, got ${entries.length}`)

  const pdfRes = await fetch(`${api}/timetable/class/${adminClass.id}/export/pdf?view=baseline`, {
    headers: { Authorization: `Bearer ${token}` },
  })
  assert(pdfRes.ok, `PDF export failed with status ${pdfRes.status}`)
  const pdfBytes = new Uint8Array(await pdfRes.arrayBuffer())
  const pdfMagic = Buffer.from(pdfBytes.slice(0, 5)).toString('ascii')
  assert(pdfMagic === '%PDF-', `Expected %PDF- header, got ${JSON.stringify(pdfMagic)}`)

  // 6. Withdraw publish and confirm draft is editable again
  await page.goto(`${state.frontendUrl}/workbench/drafts/${draftId}`, { waitUntil: 'networkidle' })
  await page.getByTestId('withdraw-draft').click()
  const box = page.locator('.el-message-box')
  await box.waitFor({ state: 'visible', timeout: 10_000 })
  await box.getByRole('button', { name: '撤回为草稿' }).click()
  await page.getByRole('button', { name: '发布课表' }).waitFor({ state: 'visible', timeout: 20_000 })
  steps.push(await captureStep(page, outDir, '07-after-withdraw', 'Withdrew published timetable back to editable draft'))

  const afterWithdraw = await apiFetch(api, token, 'get', `/timetable-drafts/${draftId}`)
  assert(afterWithdraw.draft.status === 'DRAFT', `Expected DRAFT after withdraw, got ${afterWithdraw.draft.status}`)

  return {
    feature: 'scheduling-and-publish',
    entryPoints: ['/login', '/workbench', `/workbench/drafts/${draftId}`, '/workbench/timetable'],
    seed: { semesterId: semester.id, classId: adminClass.id, draftId },
    verifiedFacts: {
      validationHardConflicts: validation.hardConflicts,
      renderedLessons,
      baselineEntryCount: entries.length,
      pdfExportBytes: pdfBytes.length,
      statusAfterWithdraw: afterWithdraw.draft.status,
    },
    steps,
  }
}

async function driveRulesAndGroups(state, page, outDir) {
  const api = state.apiUrl
  const token = await apiLoginFetch(api)
  const suffix = Math.random().toString(36).slice(2, 7)

  const semester = await apiFetch(api, token, 'post', '/semesters', {
    name: `规则实测-${suffix}`,
    startDate: '2026-09-01',
    endDate: '2027-01-20',
  })
  await apiFetch(api, token, 'post', `/semesters/${semester.id}/set-current`)
  await apiFetch(api, token, 'post', `/semesters/${semester.id}/periods/default`, {
    periodCount: 8,
    days: [1, 2, 3, 4, 5],
  })
  const teacher = await apiFetch(api, token, 'post', '/teachers', {
    name: `规则师${suffix}`,
    employeeNo: `R1-${suffix}`,
  })

  const steps = []
  await uiLogin(page, state.frontendUrl, 'admin', 'admin123')
  await page.goto(`${state.frontendUrl}/rules`, { waitUntil: 'networkidle' })
  await page.getByTestId('rule-builder').waitFor({ state: 'visible', timeout: 20_000 })
  await page.getByTestId('rule-system-baseline').waitFor({ state: 'visible', timeout: 10_000 })
  steps.push(await captureStep(page, outDir, '01-rules-empty-with-baseline', 'Rule builder opened with pinned system baseline'))

  // Add school unavailable rule
  await page.getByTestId('rule-new').click()
  const form = page.getByTestId('rule-form')
  await form.waitFor({ state: 'visible', timeout: 10_000 })
  await pickElOption(form, 'rule-subject', '全校')
  await form.getByTestId('rule-days').click()
  const dropdown = page.locator('.el-select-dropdown:visible').last()
  await dropdown.getByText('周五', { exact: true }).first().click()
  await page.keyboard.press('Escape')
  await form.getByTestId('rule-period-7').click()
  await pickElOption(form, 'rule-type', '不上课')
  await form.getByTestId('rule-submit').click()

  // Add teacher multi-day unavailable rule
  await page.getByTestId('rule-new').click()
  await pickElOption(form, 'rule-subject', `教师 · ${teacher.name}`)
  await form.getByTestId('rule-days').click()
  const dropdown2 = page.locator('.el-select-dropdown:visible').last()
  await dropdown2.getByText('周一', { exact: true }).first().click()
  await dropdown2.getByText('周三', { exact: true }).first().click()
  await page.keyboard.press('Escape')
  await form.getByTestId('rule-period-5').click()
  await form.getByTestId('rule-period-6').click()
  await pickElOption(form, 'rule-type', '不上课')
  await form.getByTestId('rule-submit').click()

  const saveDone = page.waitForResponse(
    (res) => res.url().includes('/api/constraints') && res.request().method() === 'PUT' && res.status() === 200,
  )
  await page.getByTestId('rule-save').click()
  await saveDone
  steps.push(await captureStep(page, outDir, '02-rules-saved', 'Created and saved 2 rules (school + multi-day teacher)'))

  // Reload to verify persistence in UI + independent API read
  await page.reload({ waitUntil: 'networkidle' })
  await page.getByTestId('rule-card').first().waitFor({ state: 'visible', timeout: 15_000 })
  const cardCount = await page.getByTestId('rule-card').count()
  assert(cardCount === 2, `Expected 2 rule cards after reload, got ${cardCount}`)

  const savedState = await apiFetch(api, token, 'get', '/constraints/state', undefined, {
    semesterId: semester.id,
  })
  const schoolCfg = savedState.configs.find((c) => c.type === 'CLASS_UNAVAILABLE')
  const teacherCfg = savedState.configs.find((c) => c.type === 'TEACHER_UNAVAILABLE')
  assert(schoolCfg?.entries?.length === 1, `Expected 1 CLASS_UNAVAILABLE entry, got ${JSON.stringify(schoolCfg)}`)
  assert(teacherCfg?.entries?.length === 4, `Expected 4 TEACHER_UNAVAILABLE entries (2 days x 2 periods), got ${JSON.stringify(teacherCfg)}`)
  steps.push(await captureStep(page, outDir, '03-rules-after-reload', 'Both rule cards persisted after full reload'))

  return {
    feature: 'rules-and-groups',
    entryPoints: ['/login', '/rules'],
    seed: { semesterId: semester.id, teacherId: teacher.id },
    verifiedFacts: {
      cardCountAfterReload: cardCount,
      schoolEntries: schoolCfg.entries.length,
      teacherEntries: teacherCfg.entries.length,
      configVersion: savedState.version,
    },
    steps,
  }
}

async function driveSubstitutionWorkbench(state, page, outDir) {
  const api = state.apiUrl
  const token = await apiLoginFetch(api)
  const suffix = Math.random().toString(36).slice(2, 7)
  const monday = nextMonday()
  const wednesday = shiftDate(monday, 2)
  const end = shiftDate(monday, 100)
  const lessonDate = isoDate(wednesday)

  const semester = await apiFetch(api, token, 'post', '/semesters', {
    name: `调代实测-${suffix}`,
    startDate: isoDate(monday),
    endDate: isoDate(end),
  })
  await apiFetch(api, token, 'post', `/semesters/${semester.id}/set-current`)
  await apiFetch(api, token, 'post', `/semesters/${semester.id}/periods/default`, {
    periodCount: 8,
    days: [1, 2, 3, 4, 5],
  })
  const grade = await apiFetch(api, token, 'post', `/grades?semesterId=${semester.id}`, {
    name: `高一${suffix}`,
    sortOrder: 1,
  })
  const adminClass = await apiFetch(api, token, 'post', `/classes?semesterId=${semester.id}`, {
    gradeId: grade.id,
    name: `高一1班${suffix}`,
    studentCount: 45,
  })
  const teacher = await apiFetch(api, token, 'post', '/teachers', {
    name: `原任张${suffix}`,
    employeeNo: `S1-${suffix}`,
    subject: '语文',
  })
  const subTeacher = await apiFetch(api, token, 'post', '/teachers', {
    name: `代课李${suffix}`,
    employeeNo: `S2-${suffix}`,
  })
  const course = await apiFetch(api, token, 'post', '/courses', {
    name: `语文${suffix}`,
    subject: '语文',
    allowConsecutive: false,
  })
  await apiFetch(api, token, 'post', '/assignments', {
    classId: adminClass.id,
    courseId: course.id,
    teacherId: teacher.id,
    weeklyLessons: 2,
  })

  // Solve, pin one lesson to Wednesday period 1, and publish
  const job = await apiFetch(api, token, 'post', `/scheduling-jobs?semesterId=${semester.id}`, {
    maxSeconds: 5,
  })
  let draftId = -1
  for (let i = 0; i < 120; i += 1) {
    const cur = await apiFetch(api, token, 'get', `/scheduling-jobs/${job.id}`)
    if (cur.status === 'COMPLETED') {
      draftId = cur.draftId
      break
    }
    if (cur.status === 'FAILED' || cur.status === 'CANCELLED') {
      throw new Error(`Seed solve failed: ${cur.errorMessage}`)
    }
    await sleep(500)
  }
  assert(draftId > 0, 'Seed solve timed out')

  const periods = await apiFetch(api, token, 'get', `/semesters/${semester.id}/periods`)
  const wedP1 = periods.find((p) => p.dayOfWeek === 3 && p.periodNo === 1)
  const detail = await apiFetch(api, token, 'get', `/timetable-drafts/${draftId}`)
  const lesson = detail.lessons.find((l) => l.classId === adminClass.id && l.courseId === course.id)
  await apiFetch(api, token, 'patch', `/timetable-drafts/${draftId}/lessons/${lesson.id}`, {
    periodId: wedP1.id,
    force: true,
  })
  await apiFetch(api, token, 'post', `/timetable-drafts/${draftId}/publish`)

  const steps = []
  await uiLogin(page, state.frontendUrl, 'admin', 'admin123')
  await page.goto(`${state.frontendUrl}/substitution`, { waitUntil: 'networkidle' })
  await page.getByTestId('teacher-select').waitFor({ state: 'visible', timeout: 20_000 })

  await pickElOption(page.locator('.picker-card'), 'teacher-select', teacher.name)
  await page.getByTestId('workbench-timetable').waitFor({ state: 'visible', timeout: 20_000 })
  const dateInput = page.getByTestId('lesson-date').locator('input')
  await dateInput.fill(lessonDate)
  await dateInput.press('Tab')
  const sourceCard = page.getByTestId(`workbench-cell-${lessonDate}-1`).getByTestId('pick-lesson')
  await sourceCard.waitFor({ state: 'visible', timeout: 15_000 })
  steps.push(await captureStep(page, outDir, '01-step1-source-lesson', 'Selected teacher and future lesson date'))

  await sourceCard.click()
  await page.getByTestId('wizard-next-1').click()
  await page.getByTestId('choose-cover').click()
  await page.getByTestId('substitute-picker').waitFor({ state: 'visible', timeout: 15_000 })
  await page.getByTestId(`substitute-option-${subTeacher.id}`).locator('input').check()
  await page.getByTestId('preview-reason').fill('端到端实测代课')
  steps.push(await captureStep(page, outDir, '02-step2-choose-substitute', 'Picked cover substitute teacher'))

  await page.getByTestId('wizard-next-2').click()
  await page.getByTestId('confirm-conclusion').waitFor({ state: 'visible', timeout: 15_000 })
  await page.getByTestId('cross-subject-ack').check()
  steps.push(await captureStep(page, outDir, '03-step3-confirm-diff', 'Reviewed diff and acknowledged cross-subject gate'))

  await page.getByTestId('personal-confirm').click()
  await page.getByTestId('workbench-result').waitFor({ state: 'visible', timeout: 20_000 })
  const resultText = await page.getByTestId('workbench-result').innerText()
  assert(resultText.includes('已生效') && resultText.includes('课表已更新'), `Unexpected result: ${resultText}`)
  steps.push(await captureStep(page, outDir, '04-effective-result', 'Substitution applied immediately'))

  // Independent API check on date-overlay timetable view
  const latestEntries = await apiFetch(api, token, 'get', `/timetable/class/${adminClass.id}`, undefined, {
    view: 'latest',
    date: lessonDate,
  })
  const wedEntry = latestEntries.find((e) => e.dayOfWeek === 3 && e.periodNo === 1)
  assert(wedEntry?.substituted === true, `Expected substituted=true on ${lessonDate}, got ${JSON.stringify(wedEntry)}`)
  assert(wedEntry?.teacherId === subTeacher.id, `Expected teacherId=${subTeacher.id}, got ${wedEntry?.teacherId}`)

  return {
    feature: 'substitution-workbench',
    entryPoints: ['/login', '/substitution'],
    seed: { semesterId: semester.id, classId: adminClass.id, lessonDate },
    verifiedFacts: {
      substituted: wedEntry.substituted,
      substitutionType: wedEntry.substitutionType,
      effectiveTeacherName: wedEntry.teacherName,
    },
    steps,
  }
}

async function driveManualImportAndRecipes(state, page, outDir) {
  const api = state.apiUrl
  const token = await apiLoginFetch(api)
  const suffix = Math.random().toString(36).slice(2, 7)

  const semester = await apiFetch(api, token, 'post', '/semesters', {
    name: `导入实测-${suffix}`,
    startDate: '2026-09-01',
    endDate: '2027-01-20',
  })
  await apiFetch(api, token, 'post', `/semesters/${semester.id}/set-current`)
  await apiFetch(api, token, 'post', `/semesters/${semester.id}/periods/default`, {
    periodCount: 8,
    days: [1, 2, 3, 4, 5],
  })
  const grade = await apiFetch(api, token, 'post', `/grades?semesterId=${semester.id}`, {
    name: `八年级${suffix}`,
    sortOrder: 1,
  })
  const classA = `八（1）${suffix}`
  await apiFetch(api, token, 'post', `/classes?semesterId=${semester.id}`, {
    gradeId: grade.id,
    name: classA,
    studentCount: 45,
  })
  const teacherA = `导入张${suffix}`
  await apiFetch(api, token, 'post', '/teachers', { name: teacherA, employeeNo: `MI-${suffix}` })
  const courseA = `语文${suffix}`
  await apiFetch(api, token, 'post', '/courses', { name: courseA, subject: '语文', allowConsecutive: false })

  const csvLines = [
    `班级|星期|节次,课程,教师,备注-${suffix}`,
    `${classA}|星期一|1,${courseA},${teacherA},`,
    `${classA}|星期二|2,${courseA},${teacherA},`,
    `${classA}|星期三|3,${courseA},${teacherA},`,
  ]
  const csvFile = {
    name: '实测课表.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from(csvLines.join('\n'), 'utf8'),
  }

  const aiCalls = []
  page.on('request', (req) => {
    const u = req.url()
    if (u.includes('/ai-suggest') || u.includes('/chat/completions')) aiCalls.push(u)
  })

  const steps = []
  await uiLogin(page, state.frontendUrl, 'admin', 'admin123')
  await page.goto(`${state.frontendUrl}/data/import/manual`, { waitUntil: 'networkidle' })
  await page.getByTestId('manual-file-upload').locator('input[type=file]').setInputFiles(csvFile)
  await page.getByTestId('manual-mapper').waitFor({ state: 'visible', timeout: 15_000 })
  await page.getByTestId('manual-preview-button').click()
  await page.getByTestId('stat-lessons').waitFor({ state: 'visible', timeout: 15_000 })
  steps.push(await captureStep(page, outDir, '01-manual-preview', 'Uploaded CSV and previewed 3 lessons'))

  const draftName = `手动导入草稿-${suffix}`
  await page.getByTestId('manual-draft-name').fill(draftName)
  await page.getByTestId('manual-commit').click()
  await page.getByTestId('manual-commit-result').waitFor({ state: 'visible', timeout: 20_000 })
  const commitText = await page.getByTestId('manual-commit-result').innerText()
  assert(commitText.includes('写入 3 节'), `Expected 写入 3 节, got ${commitText}`)

  const recipeName = `实测配方-${suffix}`
  await page.getByTestId('open-save-recipe').click()
  await page.getByTestId('recipe-name').fill(recipeName)
  await page.getByTestId('save-recipe-button').click()
  await page.getByTestId('recipe-saved').waitFor({ state: 'visible', timeout: 15_000 })
  steps.push(await captureStep(page, outDir, '02-commit-and-recipe-saved', 'Committed draft and saved reusable import recipe'))

  // Re-upload same CSV format and verify automatic recipe matching
  await page.goto(`${state.frontendUrl}/data/import/manual`, { waitUntil: 'networkidle' })
  await page.getByTestId('manual-file-upload').locator('input[type=file]').setInputFiles(csvFile)
  await page.getByTestId('recipe-match').waitFor({ state: 'visible', timeout: 15_000 })
  const matchText = await page.getByTestId('recipe-match').innerText()
  assert(matchText.includes('已套用配方') && matchText.includes(recipeName), `Recipe did not auto-match: ${matchText}`)
  assert(aiCalls.length === 0, `Manual import must not call AI endpoints, saw: ${aiCalls.join(', ')}`)
  steps.push(await captureStep(page, outDir, '03-recipe-auto-matched', 'Second upload auto-matched saved recipe with 0 AI calls'))

  return {
    feature: 'manual-import-and-recipes',
    entryPoints: ['/login', '/data/import/manual'],
    seed: { semesterId: semester.id, recipeName },
    verifiedFacts: {
      commitText,
      autoMatchedRecipe: recipeName,
      aiCallsCount: aiCalls.length,
    },
    steps,
  }
}

const FEATURE_RUNNERS = {
  'scheduling-and-publish': driveSchedulingAndPublish,
  'rules-and-groups': driveRulesAndGroups,
  'substitution-workbench': driveSubstitutionWorkbench,
  'manual-import-and-recipes': driveManualImportAndRecipes,
}

async function runSingleFeature(state, featureName, headed) {
  const runner = FEATURE_RUNNERS[featureName]
  if (!runner) {
    throw new Error(
      `Unknown feature "${featureName}". Available: ${Object.keys(FEATURE_RUNNERS).join(', ')}, smoke-all`,
    )
  }

  const outDir = path.join(state.evidenceDir, featureName)
  fs.mkdirSync(outDir, { recursive: true })

  const { chromium } = loadPlaywright()
  const browser = await chromium.launch({ headless: !headed })
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  const page = await context.newPage()

  const consoleErrors = []
  const pageErrors = []
  const failedRequests = []
  page.on('console', (msg) => {
    if (msg.type() === 'error') consoleErrors.push(msg.text())
  })
  page.on('pageerror', (err) => {
    pageErrors.push(String(err))
  })
  page.on('response', (res) => {
    if (res.url().includes('/api/') && res.status() >= 400) {
      failedRequests.push({ method: res.request().method(), url: res.url(), status: res.status() })
    }
  })

  const startedAt = new Date().toISOString()
  let result = null
  let failure = null

  try {
    result = await runner(state, page, outDir)
    assert(pageErrors.length === 0, `Uncaught page errors: ${pageErrors.join(' | ')}`)
    assert(consoleErrors.length === 0, `Console errors: ${consoleErrors.join(' | ')}`)
  } catch (err) {
    failure = String(err.stack || err)
    try {
      await captureStep(page, outDir, '99-failure', `Failure state: ${err.message}`)
    } catch {
      // ignore screenshot failure on crashed page
    }
  } finally {
    await context.close()
    await browser.close()
  }

  const diagnostics = { consoleErrors, pageErrors, failedRequests }
  fs.writeFileSync(
    path.join(outDir, 'console-and-network.json'),
    JSON.stringify(diagnostics, null, 2),
    'utf8',
  )

  const proof = {
    runId: state.runId,
    gitHead: state.gitHead,
    feature: featureName,
    status: failure ? 'FAILED' : 'PASSED',
    startedAt,
    finishedAt: new Date().toISOString(),
    frontendUrl: state.frontendUrl,
    backendUrl: state.backendUrl,
    ...(result || {}),
    diagnostics: {
      consoleErrorsCount: consoleErrors.length,
      pageErrorsCount: pageErrors.length,
      failedApiResponsesCount: failedRequests.length,
    },
    ...(failure ? { error: failure } : {}),
  }

  const proofPath = path.join(outDir, 'proof.json')
  fs.writeFileSync(proofPath, JSON.stringify(proof, null, 2), 'utf8')

  if (failure) {
    console.error(`[drive] FAILED ${featureName} -> ${path.relative(REPO_ROOT, proofPath)}`)
    throw new Error(failure)
  }

  console.log(`[drive] PASSED ${featureName} -> ${path.relative(REPO_ROOT, proofPath)}`)
  return proof
}

async function cmdDrive(positionals, flags) {
  const feature = positionals[1]
  if (!feature) {
    throw new Error('Missing <feature>. Example: drive scheduling-and-publish')
  }
  const state = resolveRunState(typeof flags['run-id'] === 'string' ? flags['run-id'] : undefined)
  if (!flags['repo-root'] && state.repoRoot && isPaibanRepoRoot(state.repoRoot)) {
    setRepoRoot(state.repoRoot)
  }
  const headed = Boolean(flags.headed)

  if (feature === 'smoke-all') {
    const results = []
    for (const name of Object.keys(FEATURE_RUNNERS)) {
      // eslint-disable-next-line no-await-in-loop
      results.push(await runSingleFeature(state, name, headed))
    }
    const summaryPath = path.join(state.evidenceDir, 'summary.json')
    const summary = {
      runId: state.runId,
      gitHead: state.gitHead,
      status: 'PASSED',
      features: results.map((r) => ({ feature: r.feature, status: r.status, verifiedFacts: r.verifiedFacts })),
    }
    fs.writeFileSync(summaryPath, JSON.stringify(summary, null, 2), 'utf8')
    console.log(JSON.stringify(summary, null, 2))
    return
  }

  const proof = await runSingleFeature(state, feature, headed)
  console.log(JSON.stringify(proof, null, 2))
}

// ---------------------------------------------------------------------------
// Command: spec (runs an existing Playwright spec cleanly with isolated ports)
// ---------------------------------------------------------------------------

async function cmdSpec(positionals, flags, passthrough) {
  const specPaths = positionals.slice(1)
  if (specPaths.length === 0) {
    throw new Error('Missing <e2e-spec-path>. Example: spec e2e/scheduling.spec.ts')
  }
  const runId = typeof flags['run-id'] === 'string' ? flags['run-id'] : defaultRunId()
  const backendPort = await findFreePort(28380)
  const frontendPort = await findFreePort(25373, new Set([backendPort]))
  const evidenceDir = path.join(EVIDENCE_BASE, runId, 'specs')
  fs.mkdirSync(evidenceDir, { recursive: true })

  const jdkHome = findLocalJdk()
  const env = {
    ...process.env,
    PAIBAN_E2E_ISOLATED: '1',
    PAIBAN_E2E_BACKEND_PORT: String(backendPort),
    PAIBAN_E2E_FRONTEND_PORT: String(frontendPort),
    PAIBAN_E2E_API: `http://127.0.0.1:${backendPort}/api`,
    PAIBAN_E2E_SCREENSHOTS: evidenceDir,
    ...(jdkHome ? { JAVA_HOME: jdkHome } : {}),
  }
  const m2Home = path.join(TOOLS_DIR, 'm2home')
  const m2Repo = path.join(TOOLS_DIR, 'm2repo')
  const settings = path.join(TOOLS_DIR, 'maven-settings.xml')
  if (fs.existsSync(m2Home)) env.MAVEN_USER_HOME = m2Home
  if (fs.existsSync(settings) && fs.existsSync(m2Repo)) {
    env.MAVEN_ARGS = `-s "${settings}" -Dmaven.repo.local=${m2Repo}`
  }

  const viteCache = path.join(FRONTEND_DIR, 'node_modules', '.vite')
  if (fs.existsSync(viteCache)) fs.rmSync(viteCache, { recursive: true, force: true })

  const pwCli = path.join(FRONTEND_DIR, 'node_modules', '@playwright', 'test', 'cli.js')
  const res = spawnSync(process.execPath, [pwCli, 'test', ...specPaths, ...passthrough], {
    cwd: FRONTEND_DIR,
    env,
    stdio: 'inherit',
  })
  if (res.status !== 0) {
    process.exit(res.status || 1)
  }
  console.log(`[spec] PASSED ${specPaths.join(' ')} (evidence dir: ${path.relative(REPO_ROOT, evidenceDir)})`)
}

// ---------------------------------------------------------------------------
// Command: cleanup (kills ONLY tracked PIDs, NEVER deletes proof artifacts)
// ---------------------------------------------------------------------------

async function teardownOne(state) {
  console.log(`[cleanup] Stopping run ${state.runId} (backendPid=${state.backendPid}, frontendPid=${state.frontendPid})...`)
  killPidTree(state.frontendPid)
  killPidTree(state.backendPid)

  // Wait briefly for ports to release.
  for (let i = 0; i < 20; i += 1) {
    // eslint-disable-next-line no-await-in-loop
    const b = await isPortListening(state.backendPort)
    // eslint-disable-next-line no-await-in-loop
    const f = await isPortListening(state.frontendPort)
    if (!b && !f) break
    // eslint-disable-next-line no-await-in-loop
    await sleep(250)
  }

  const backendStillListening = await isPortListening(state.backendPort)
  const frontendStillListening = await isPortListening(state.frontendPort)

  if (state.scratchDir && fs.existsSync(state.scratchDir)) {
    fs.rmSync(state.scratchDir, { recursive: true, force: true })
  }

  if (fs.existsSync(LATEST_POINTER)) {
    try {
      const latest = JSON.parse(fs.readFileSync(LATEST_POINTER, 'utf8'))
      if (latest.runId === state.runId) {
        fs.rmSync(LATEST_POINTER, { force: true })
      }
    } catch {
      fs.rmSync(LATEST_POINTER, { force: true })
    }
  }

  const evidenceExists = state.evidenceDir && fs.existsSync(state.evidenceDir)
  console.log(
    JSON.stringify(
      {
        runId: state.runId,
        cleanedScratchDir: state.scratchDir,
        portsReleased: !backendStillListening && !frontendStillListening,
        evidencePreserved: Boolean(evidenceExists),
        evidenceDir: state.evidenceDir,
      },
      null,
      2,
    ),
  )

  if (backendStillListening || frontendStillListening) {
    throw new Error(
      `Ports still listening after teardown: backend:${state.backendPort}=${backendStillListening}, frontend:${state.frontendPort}=${frontendStillListening}`,
    )
  }
}

async function cmdCleanup(flags) {
  if (flags.all) {
    const tmp = os.tmpdir()
    const entries = fs.readdirSync(tmp).filter((name) => name.startsWith(SCRATCH_PREFIX))
    if (entries.length === 0) {
      console.log('[cleanup] No active verification runs found.')
      return
    }
    for (const entry of entries) {
      const statePath = path.join(tmp, entry, 'state.json')
      if (fs.existsSync(statePath)) {
        const state = JSON.parse(fs.readFileSync(statePath, 'utf8'))
        // eslint-disable-next-line no-await-in-loop
        await teardownOne(state)
      } else {
        fs.rmSync(path.join(tmp, entry), { recursive: true, force: true })
      }
    }
    return
  }

  const state = resolveRunState(typeof flags['run-id'] === 'string' ? flags['run-id'] : undefined)
  if (!flags['repo-root'] && state.repoRoot && isPaibanRepoRoot(state.repoRoot)) {
    setRepoRoot(state.repoRoot)
  }
  await teardownOne(state)
}

// ---------------------------------------------------------------------------
// Command: lint-docs (checks skill/feature docs against script & frontend src)
// ---------------------------------------------------------------------------

function walkFiles(dir, predicate) {
  const out = []
  if (!fs.existsSync(dir)) return out
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name)
    if (entry.isDirectory()) {
      out.push(...walkFiles(full, predicate))
    } else if (predicate(full)) {
      out.push(full)
    }
  }
  return out
}

function collectLiveTestIds() {
  const srcFiles = walkFiles(
    path.join(FRONTEND_DIR, 'src'),
    (f) => /\.(vue|ts|tsx|js)$/.test(f) && !/\.(spec|test)\.(ts|tsx|js)$/.test(f),
  )
  const literals = new Set()
  const prefixes = new Set()

  for (const file of srcFiles) {
    const text = fs.readFileSync(file, 'utf8')
    for (const m of text.matchAll(
      /(?:data-testid|[a-z-]*test-id|[A-Za-z]*TestId)["']?\s*[:=]\s*["']([A-Za-z0-9_.-]+)["']/g,
    )) {
      literals.add(m[1])
    }
    for (const m of text.matchAll(/:data-testid\s*=\s*"([^"]*)"/g)) {
      for (const q of m[1].matchAll(/["']([A-Za-z0-9_.-]+)["']/g)) literals.add(q[1])
      for (const t of m[1].matchAll(/`([A-Za-z0-9_.-]+)\$\{/g)) prefixes.add(t[1])
    }
    for (const m of text.matchAll(/:data-testid\s*=\s*'([^']*)'/g)) {
      for (const q of m[1].matchAll(/["']([A-Za-z0-9_.-]+)["']/g)) literals.add(q[1])
      for (const t of m[1].matchAll(/`([A-Za-z0-9_.-]+)\$\{/g)) prefixes.add(t[1])
    }
    for (const m of text.matchAll(/`([A-Za-z0-9_.-]*[-_])\$\{/g)) {
      prefixes.add(m[1])
    }
    for (const m of text.matchAll(/data-testid["']?\s*[:=]\s*["']([A-Za-z0-9_.-]+)["']\s*\+/g)) {
      prefixes.add(m[1])
    }
  }
  return { literals, prefixes }
}

function cmdLintDocs() {
  const repoSkillDir = path.join(REPO_ROOT, '.agents', 'skills', 'verify-paiban')
  const skillDir = fs.existsSync(repoSkillDir) ? repoSkillDir : path.resolve(__dirname, '..')
  const skillPath = path.join(skillDir, 'SKILL.md')
  const featuresDir = path.join(skillDir, 'features')
  const readmePath = path.join(featuresDir, 'README.md')
  const errors = []

  const skillText = fs.readFileSync(skillPath, 'utf8')
  const readmeText = fs.readFileSync(readmePath, 'utf8')
  const selfText = fs.readFileSync(__filename, 'utf8')

  // 1. Feature file contract & README index parity
  const featureEntries = fs
    .readdirSync(featuresDir)
    .filter((name) => name.endsWith('.md') && name !== 'README.md')
    .sort()
  const expectedH2 = [
    '## Sub-features',
    '## How to reach it',
    '## Driving it with control-paiban',
    '## Gotchas',
  ]
  const readmeLinks = [...readmeText.matchAll(/\(\.\/([a-z0-9-]+\.md)\)/g)].map((m) => m[1])
  for (const linked of readmeLinks) {
    if (!fs.existsSync(path.join(featuresDir, linked))) {
      errors.push(`features/README.md: dead link ./${linked}`)
    }
  }
  for (const file of featureEntries) {
    const text = fs.readFileSync(path.join(featuresDir, file), 'utf8')
    if (!/^#\s+\S/m.test(text)) {
      errors.push(`features/${file}: missing H1 heading`)
    }
    const h2 = [...text.matchAll(/^## .+$/gm)].map((m) => m[0].trim())
    if (h2.join('|') !== expectedH2.join('|')) {
      errors.push(`features/${file}: expected H2 [${expectedH2.join(', ')}], got [${h2.join(', ')}]`)
    }
    if (!/^Preconditions:$/m.test(text)) {
      errors.push(`features/${file}: missing Preconditions: line`)
    }
    if (!readmeLinks.includes(file)) {
      errors.push(`features/${file}: missing ./${file} entry in features/README.md`)
    }
  }

  // 2. drive <name> and spec e2e/<file> references
  const allDocFiles = [skillPath, readmePath, ...featureEntries.map((f) => path.join(featuresDir, f))]
  const validDrives = new Set([...Object.keys(FEATURE_RUNNERS), 'smoke-all'])
  const { literals, prefixes } = collectLiveTestIds()
  let driveRefs = 0
  let specRefs = 0
  let testIdRefs = 0

  for (const docPath of allDocFiles) {
    const rel = path.relative(skillDir, docPath).replace(/\\/g, '/')
    const text = fs.readFileSync(docPath, 'utf8')
    for (const m of text.matchAll(/control-paiban\.mjs\s+drive\s+([a-z0-9-]+)/g)) {
      const target = m[1]
      driveRefs += 1
      if (!validDrives.has(target)) {
        errors.push(`${rel}: unknown drive target "${target}"`)
      }
    }
    for (const m of text.matchAll(/control-paiban\.mjs\s+spec\s+(e2e\/[A-Za-z0-9_.-]+\.spec\.ts)/g)) {
      const specRel = m[1]
      specRefs += 1
      if (!fs.existsSync(path.join(FRONTEND_DIR, specRel))) {
        errors.push(`${rel}: missing Playwright spec frontend/${specRel}`)
      }
    }
    for (const m of text.matchAll(/data-testid="([^"]+)"/g)) {
      const id = m[1]
      if (id.includes('<') || id.includes('{') || id.includes('...')) continue
      testIdRefs += 1
      const hasExact = literals.has(id)
      const hasPrefix = [...prefixes].some((p) => id.startsWith(p))
      if (!hasExact && !hasPrefix) {
        errors.push(`${rel}: missing data-testid "${id}" in frontend/src`)
      }
    }
  }

  // 3. doctor check parity
  const doctorBodyMatch = selfText.match(/async function cmdDoctor[\s\S]*?const allOk = checks\.every/)
  const doctorChecks = doctorBodyMatch
    ? [...doctorBodyMatch[0].matchAll(/checks\.push\(\{\s*(?:\r?\n\s*)?name:\s*'([a-z0-9_]+)'/g)].map((m) => m[1])
    : []
  if (doctorChecks.length === 0) {
    errors.push('control-paiban.mjs: failed to parse cmdDoctor checks')
  } else {
    for (const name of doctorChecks) {
      if (!skillText.includes(`\`${name}\``)) {
        errors.push(`SKILL.md: missing doctor check \`${name}\``)
      }
    }
    if (doctorChecks.length === 7 && !/all seven checks pass/i.test(skillText)) {
      errors.push('SKILL.md: doctor section should match cmdDoctor check count (7)')
    }
  }

  // 4. proof.json key parity in features/README.md
  const proofLine = readmeText.split(/\r?\n/).find((line) => line.includes('in `proof.json`'))
  if (!proofLine) {
    errors.push('features/README.md: missing proof.json key summary line')
  } else {
    const citedKeys = [...proofLine.matchAll(/`([a-zA-Z0-9_]+)`/g)]
      .map((m) => m[1])
      .filter((k) => k !== 'proof')
    for (const key of citedKeys) {
      const keyPattern = new RegExp(`\\b${key}\\b\\s*(?::|,|\\})`)
      if (!keyPattern.test(selfText)) {
        errors.push(`features/README.md: proof.json key \`${key}\` not found in control-paiban.mjs`)
      }
    }
  }

  if (errors.length > 0) {
    for (const err of errors) console.error(`[lint-docs] FAIL: ${err}`)
    process.exit(1)
  }

  console.log(
    `[lint-docs] ok (${featureEntries.length} feature docs, ${driveRefs} drive refs, ${specRefs} spec refs, ${doctorChecks.length} doctor checks, ${testIdRefs} data-testid literals)`,
  )
}

// ---------------------------------------------------------------------------
// Main dispatcher
// ---------------------------------------------------------------------------

async function main() {
  const { positionals, flags, passthrough } = parseArgs(process.argv.slice(2))
  const cmd = positionals[0]
  if (!cmd || cmd === '--help' || cmd === '-h' || flags.help) {
    usage()
    process.exit(0)
  }

  setRepoRoot(resolveRepoRoot(flags))

  switch (cmd) {
    case 'launch':
      await cmdLaunch(flags)
      break
    case 'doctor':
      await cmdDoctor(flags)
      break
    case 'drive':
      await cmdDrive(positionals, flags)
      break
    case 'spec':
      await cmdSpec(positionals, flags, passthrough)
      break
    case 'cleanup':
      await cmdCleanup(flags)
      break
    case 'lint-docs':
      cmdLintDocs()
      break
    default:
      console.error(`Unknown command: ${cmd}`)
      usage()
      process.exit(2)
  }
}

main().catch((err) => {
  console.error(`[control-paiban] ERROR: ${err.message || err}`)
  process.exit(1)
})
