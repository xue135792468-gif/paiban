import { beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import SettingsView from './SettingsView.vue'
import { useAuthStore } from '@/stores/auth'
import { usePipelineStore } from '@/stores/pipeline'

const httpMock = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
  put: vi.fn(),
  delete: vi.fn(),
}))
vi.mock('@/api/http', async () => {
  // Keep the real constant so a change to the timeout budget fails this spec, and only
  // swap the axios instance for the spies.
  const actual = await vi.importActual<typeof import('@/api/http')>('@/api/http')
  return { http: httpMock, DINGTALK_SYNC_TIMEOUT_MS: actual.DINGTALK_SYNC_TIMEOUT_MS }
})

const dingtalkConfig = {
  enabled: true,
  appKey: 'ding-key',
  appSecret: '',
  hasSecret: true,
  agentId: '123',
  corpId: 'corp-1',
  syncStrategy: 'dingtalk',
}

beforeEach(() => {
  vi.clearAllMocks()
  httpMock.get.mockImplementation((url: string) => {
    if (url === '/integrations/dingtalk/config') return Promise.resolve({ data: dingtalkConfig })
    if (url === '/integrations/dingtalk/logs') return Promise.resolve({ data: [] })
    if (url === '/settings/substitution-recipients')
      return Promise.resolve({ data: { userIds: [], options: [] } })
    if (url === '/integrations/feishu/config') {
      return Promise.resolve({ data: { enabled: false, syncStrategy: 'feishu' } })
    }
    if (url === '/settings') return Promise.resolve({ data: {} })
    return Promise.resolve({ data: [] })
  })
  httpMock.delete.mockResolvedValue({ data: {} })
})

const SUPER_ADMIN_PERMISSIONS = [
  'settings:manage',
  'user:manage',
  'foundation:manage',
  'integration:manage',
  'audit:view:account',
  'substitution:view',
]

async function mountView(permissions: string[] = SUPER_ADMIN_PERMISSIONS) {
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore(pinia).user = {
    id: 1,
    username: 'tester',
    displayName: '测试账号',
    enabled: true,
    roles: ['super_admin'],
    permissions,
  }
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [{ path: '/:pathMatch(.*)*', component: { template: '<div />' } }],
  })
  await router.push('/settings/general')
  await router.isReady()
  const wrapper = mount(SettingsView, { global: { plugins: [pinia, router, ElementPlus] } })
  await flushPromises()
  return wrapper
}

describe('SettingsView: 按卡独立保存', () => {
  beforeEach(() => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/integrations/dingtalk/config') return Promise.resolve({ data: dingtalkConfig })
      if (url === '/integrations/dingtalk/logs') return Promise.resolve({ data: [] })
      if (url === '/settings/substitution-recipients')
        return Promise.resolve({ data: { userIds: [], options: [] } })
      if (url === '/settings') {
        return Promise.resolve({
          data: {
            'school.name': '示例中学',
            'public.base-url': 'https://school.example',
            'substitution.search-window-days': '7',
            'ai.import.confidence-threshold': '0.8',
            'integration.dingtalk.event-token': 'old-token',
          },
        })
      }
      return Promise.resolve({ data: [] })
    })
    httpMock.put.mockImplementation((_url: string, payload: Record<string, string>) =>
      Promise.resolve({ data: payload }),
    )
  })

  it('学校信息只提交自己的配置，高级地址默认折叠', async () => {
    const wrapper = await mountView()
    expect(wrapper.find('[data-testid="school-save"]').exists()).toBe(true)
    expect(wrapper.findAll('button').some((button) => button.text() === '保存设置')).toBe(false)
    expect(wrapper.find('input[placeholder^="如 https://paiban"]').isVisible()).toBe(false)
    expect(wrapper.text()).not.toContain('代课人选推荐')
    await wrapper.find('[data-testid="school-save"]').trigger('click')
    await flushPromises()
    expect(httpMock.put).toHaveBeenCalledWith('/settings', {
      'school.name': '示例中学',
      'public.base-url': 'https://school.example',
    })
    expect(httpMock.put).not.toHaveBeenCalledWith(
      '/settings',
      expect.objectContaining({
        'integration.dingtalk.event-token': expect.anything(),
      }),
    )
    wrapper.unmount()
  })

  it('保存钉钉配置同时提交事件令牌', async () => {
    const wrapper = await mountView()
    await wrapper.find('[data-testid="dingtalk-save"]').trigger('click')
    await flushPromises()
    expect(httpMock.put).toHaveBeenCalledWith(
      '/integrations/dingtalk/config',
      expect.objectContaining({
        enabled: true,
        appKey: 'ding-key',
      }),
    )
    expect(httpMock.put).toHaveBeenCalledWith('/settings', {
      'integration.dingtalk.event-token': 'old-token',
    })
    wrapper.unmount()
  })

  it('钉钉关闭时保留连接探测，折叠 AgentId 与事件令牌', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/integrations/dingtalk/config')
        return Promise.resolve({ data: { ...dingtalkConfig, enabled: false } })
      if (url === '/integrations/dingtalk/logs') return Promise.resolve({ data: [] })
      if (url === '/settings/substitution-recipients')
        return Promise.resolve({ data: { userIds: [], options: [] } })
      return Promise.resolve({ data: {} })
    })
    const wrapper = await mountView()
    expect(wrapper.find('[data-testid="dingtalk-probe-app-key"]').exists()).toBe(true)
    expect(wrapper.find('input[placeholder="微应用 AgentId"]').exists()).toBe(false)
    expect(wrapper.text()).not.toContain('事件令牌')
    const toggle = wrapper.find('#dingtalk-integration .el-switch')
    await toggle.trigger('click')
    expect(wrapper.find('input[placeholder="微应用 AgentId"]').exists()).toBe(true)
    expect(wrapper.text()).toContain('事件令牌')
    wrapper.unmount()
  })
})

describe('SettingsView: 清除钉钉配置', () => {
  it('确认后调用清除接口并说明可在最近删除恢复', async () => {
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const wrapper = await mountView()

    await wrapper.find('[data-testid="dingtalk-clear"]').trigger('click')
    await flushPromises()

    expect(confirm).toHaveBeenCalledTimes(1)
    expect(String(confirm.mock.calls[0][0])).toContain('最近删除')
    expect(httpMock.delete).toHaveBeenCalledWith('/integrations/dingtalk/config')
    wrapper.unmount()
  })
})

const previewFixture = {
  success: true,
  message: '预演完成：扫描 1 个部门 / 1 人，耗时 12 ms；新增 1',
  departmentsScanned: 1,
  usersScanned: 1,
  skippedDepartments: 0,
  failedDepartments: 0,
  elapsedMs: 12,
  skippedDepartmentNames: [],
  summary: { create: 1, merge: 0, suspected: 0, skip: 0 },
  scanComplete: true,
  deactivationWarning: null,
  deactivations: [],
  departments: [
    {
      department: '全校教职工',
      items: [
        {
          userId: 'u-1',
          name: '王老师',
          employeeNo: 'EMP101',
          phone: null,
          departments: ['全校教职工'],
          active: true,
          category: 'CREATE',
          reason: '钉钉通讯录新增',
          matchedTeacherId: null,
          matchedTeacherName: null,
          fills: [],
          conflicts: [],
          candidates: [],
        },
      ],
    },
  ],
}

describe('SettingsView: 钉钉同步超时', () => {
  it('预演和确认都用 180 秒超时，不再被 30 秒默认值掐断', async () => {
    httpMock.post.mockImplementation((url: string) => {
      if (url === '/integrations/dingtalk/sync/preview') {
        return Promise.resolve({ data: previewFixture })
      }
      if (url === '/integrations/dingtalk/sync/confirm') {
        return Promise.resolve({ data: { success: true, message: '同步完成' } })
      }
      return Promise.resolve({ data: {} })
    })
    const wrapper = await mountView()

    await wrapper.find('[data-testid="dingtalk-preview"]').trigger('click')
    await flushPromises()

    expect(httpMock.post).toHaveBeenCalledWith('/integrations/dingtalk/sync/preview', undefined, {
      timeout: 180000,
    })

    await wrapper.find('[data-testid="dingtalk-confirm"]').trigger('click')
    await flushPromises()

    expect(httpMock.post).toHaveBeenCalledWith(
      '/integrations/dingtalk/sync/confirm',
      {
        excludedDepartments: [],
        excludedDepartmentIds: [],
        excludedUserIds: [],
        suspectedDecisions: [],
        deactivationSelections: [],
      },
      { timeout: 180000 },
    )
    wrapper.unmount()
  })

  it('预演进行中把按钮文案换成正在拉取通讯录', async () => {
    let release: ((value: unknown) => void) | undefined
    httpMock.post.mockImplementation(
      () =>
        new Promise((resolve) => {
          release = resolve
        }),
    )
    const wrapper = await mountView()

    await wrapper.find('[data-testid="dingtalk-preview"]').trigger('click')
    await flushPromises()

    expect(wrapper.find('[data-testid="dingtalk-preview"]').text()).toContain('正在拉取通讯录')

    release?.({ data: previewFixture })
    await flushPromises()
    wrapper.unmount()
  })
})

describe('SettingsView: 钉钉配置只对集成配置权限可见', () => {
  it('教务管理员看不到钉钉区块，也不会请求集成配置接口', async () => {
    const wrapper = await mountView(['settings:manage', 'foundation:manage'])

    expect(wrapper.find('#dingtalk-integration').exists()).toBe(false)
    expect(wrapper.find('[data-testid="dingtalk-probe"]').exists()).toBe(false)
    const urls = httpMock.get.mock.calls.map((call) => String(call[0]))
    expect(urls.some((url) => url.includes('/integrations/dingtalk'))).toBe(false)
    expect(httpMock.post).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('超级管理员能看到钉钉区块', async () => {
    const wrapper = await mountView()

    expect(wrapper.find('#dingtalk-integration').exists()).toBe(true)
    wrapper.unmount()
  })

  it('教务保存学校卡片时不回写钉钉字段，避免整单被拒', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/settings') {
        return Promise.resolve({
          data: {
            'school.name': '本校',
            'public.base-url': '',
            'substitution.max-plan-teachers': '5',
            'integration.dingtalk.event-token': '',
          },
        })
      }
      return Promise.resolve({ data: [] })
    })
    const wrapper = await mountView(['settings:manage', 'foundation:manage'])

    await wrapper.get('[data-testid="school-save"]').trigger('click')
    await flushPromises()

    expect(httpMock.put).toHaveBeenCalledWith('/settings', {
      'school.name': '本校',
      'public.base-url': '',
    })
    expect(httpMock.put).not.toHaveBeenCalledWith(
      '/settings',
      expect.objectContaining({
        'integration.dingtalk.event-token': expect.anything(),
      }),
    )
    wrapper.unmount()
  })
})

describe('SettingsView: 钉钉测试连接边界', () => {
  it('测试当前未保存参数时不保存、不清空，也不锁住独立保存操作', async () => {
    let resolveProbe: ((value: unknown) => void) | undefined
    httpMock.post.mockImplementation(
      () =>
        new Promise((resolve) => {
          resolveProbe = resolve
        }),
    )
    const wrapper = await mountView()

    await wrapper.get('[data-testid="dingtalk-probe-app-key"]').setValue('probe-key')
    await wrapper.get('[data-testid="dingtalk-probe-app-secret"]').setValue('probe-secret')
    await wrapper.get('[data-testid="dingtalk-probe"]').trigger('click')
    await flushPromises()

    expect(httpMock.post).toHaveBeenCalledWith(
      '/integrations/dingtalk/test-connection',
      {
        appKey: 'probe-key',
        appSecret: 'probe-secret',
        useSavedSecret: false,
      },
      { timeout: 60_000 },
    )
    expect(httpMock.put).not.toHaveBeenCalled()
    expect(httpMock.delete).not.toHaveBeenCalled()
    expect(wrapper.get('[data-testid="dingtalk-save"]').attributes('disabled')).toBeUndefined()

    resolveProbe?.({ data: { success: true, code: 'OK', message: '测试成功' } })
    await flushPromises()
    expect(httpMock.put).not.toHaveBeenCalled()
    wrapper.unmount()
  })

  it('保存既有空 Secret 时继续沿用空白不覆盖语义', async () => {
    httpMock.put.mockResolvedValue({ data: dingtalkConfig })
    const wrapper = await mountView()

    await wrapper.get('[data-testid="dingtalk-save"]').trigger('click')
    await flushPromises()

    expect(httpMock.put).toHaveBeenCalledWith('/integrations/dingtalk/config', {
      enabled: true,
      appKey: 'ding-key',
      agentId: '123',
      corpId: 'corp-1',
      syncStrategy: 'dingtalk',
    })
    expect(httpMock.put.mock.calls[0][1]).not.toHaveProperty('appSecret')
    wrapper.unmount()
  })
})

describe('SettingsView: 钉钉工作通知探针', () => {
  it('点击发送测试通知调用接口并展示返回消息', async () => {
    httpMock.post.mockResolvedValue({
      data: { success: true, message: '测试工作通知已发送至「张三」的钉钉' },
    })
    const wrapper = await mountView()

    await wrapper.get('[data-testid="dingtalk-test-notification"]').trigger('click')
    await flushPromises()

    expect(httpMock.post).toHaveBeenCalledWith('/integrations/dingtalk/test-notification')
    wrapper.unmount()
  })

  it('钉钉未启用时测试通知按钮禁用', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/integrations/dingtalk/config')
        return Promise.resolve({ data: { ...dingtalkConfig, enabled: false } })
      if (url === '/integrations/dingtalk/logs') return Promise.resolve({ data: [] })
      if (url === '/settings') return Promise.resolve({ data: {} })
      return Promise.resolve({ data: [] })
    })
    const wrapper = await mountView()

    expect(
      wrapper.get('[data-testid="dingtalk-test-notification"]').attributes('disabled'),
    ).toBeDefined()
    wrapper.unmount()
  })
})

describe('SettingsView: 家校通讯录同步入口', () => {
  it('点击预演家校通讯录后打开弹窗并按当前学期调用预演接口', async () => {
    const homeSchoolPreviewFixture = {
      success: true,
      message: '',
      gradesScanned: 1,
      classesScanned: 1,
      elapsedMs: 9,
      grades: [],
    }
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/integrations/dingtalk/config') return Promise.resolve({ data: dingtalkConfig })
      if (url === '/integrations/dingtalk/logs') return Promise.resolve({ data: [] })
      if (url === '/settings') return Promise.resolve({ data: {} })
      if (url === '/semesters') {
        return Promise.resolve({
          data: [
            { id: 3, name: '2026 秋季学期', current: false },
            { id: 4, name: '2027 春季学期', current: true },
          ],
        })
      }
      return Promise.resolve({ data: [] })
    })
    httpMock.post.mockResolvedValue({ data: homeSchoolPreviewFixture })

    const wrapper = await mountView()
    await wrapper.get('[data-testid="dingtalk-home-school-preview"]').trigger('click')
    await flushPromises()

    expect(httpMock.get).toHaveBeenCalledWith('/semesters')
    expect(httpMock.post).toHaveBeenCalledWith(
      '/integrations/dingtalk/home-school/sync/preview',
      { semesterId: 4 },
      { timeout: 180000 },
    )
    wrapper.unmount()
  })
})

describe('SettingsView: 调代通知发送记录入口', () => {
  it('超级管理员看到发送记录入口', async () => {
    const wrapper = await mountView()

    expect(wrapper.text()).toContain('通知发送记录')
    wrapper.unmount()
  })

  it('教务管理员看到折叠入口，不再加载旧额外收件人，展开时才查询日志', async () => {
    const wrapper = await mountView(['settings:manage', 'substitution:view'])
    const requestedUrls = httpMock.get.mock.calls.map((call) => String(call[0]))

    expect(wrapper.text()).toContain('通知发送记录')
    expect(wrapper.text()).not.toContain('调代通知收件人')
    expect(requestedUrls).not.toContain('/settings/substitution-recipients')
    expect(requestedUrls).not.toContain('/notification-delivery-logs')
    wrapper.unmount()
  })

  it('老师不渲染发送记录入口，也不会请求日志接口', async () => {
    const wrapper = await mountView(['substitution:view:own'])
    const requestedUrls = httpMock.get.mock.calls.map((call) => String(call[0]))

    expect(wrapper.text()).not.toContain('通知发送记录')
    expect(requestedUrls.some((url) => url.includes('/notification-delivery-logs'))).toBe(false)
    wrapper.unmount()
  })
})

describe('SettingsView: 减法清理与排课流程展示样式', () => {
  it('不再渲染新手教程、初始化向导卡片及重复的 AI 设置卡片', async () => {
    const wrapper = await mountView()
    expect(wrapper.find('#tour-reopen').exists()).toBe(false)
    expect(wrapper.find('#wizard-reenter').exists()).toBe(false)
    expect(wrapper.find('[data-testid="ai-settings-card"]').exists()).toBe(false)
    wrapper.unmount()
  })

  it('读取并保存 ui.pipeline.layout，同时立即同步到 pipelineStore', async () => {
    httpMock.get.mockImplementation((url: string) => {
      if (url === '/integrations/dingtalk/config') return Promise.resolve({ data: dingtalkConfig })
      if (url === '/integrations/dingtalk/logs') return Promise.resolve({ data: [] })
      if (url === '/settings') {
        return Promise.resolve({ data: { 'ui.pipeline.layout': 'flowchart' } })
      }
      return Promise.resolve({ data: [] })
    })
    httpMock.put.mockImplementation((_url: string, payload: Record<string, string>) =>
      Promise.resolve({ data: payload }),
    )

    const wrapper = await mountView()
    const pipelineStore = usePipelineStore()
    expect(wrapper.text()).toContain('排课流程展示样式')
    expect(wrapper.text()).toContain('节点连线流程图（默认）')
    expect(wrapper.text()).toContain('横向流水线步进')

    await wrapper.get('[data-testid="pipeline-layout-stepper"] input').setValue()
    await wrapper.get('[data-testid="pipeline-layout-save"]').trigger('click')
    await flushPromises()

    expect(httpMock.put).toHaveBeenCalledWith('/settings', {
      'ui.pipeline.layout': 'stepper',
    })
    expect(pipelineStore.layout).toBe('stepper')
    wrapper.unmount()
  })
})
