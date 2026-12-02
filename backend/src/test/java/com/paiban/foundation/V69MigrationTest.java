package com.paiban.foundation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * V69 adds nullable {@code dingtalk_dept_id} columns and semester-scoped unique
 * indexes on {@code grade} and {@code admin_class}. Standard unique indexes treat
 * every NULL as distinct on both H2 2.3 and PostgreSQL, so many unsynced rows may
 * coexist while a real external department id stays unique inside one semester.
 */
class V69MigrationTest {

    private String url;

    @BeforeEach
    void freshDatabase() {
        url = "jdbc:h2:mem:v69_dingtalk_dept_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
    }

    @Test
    void addsNullableColumnsAndSemesterScopedUniqueIndexes() throws Exception {
        migrateTo("68");
        Seed seed = seedSchool();

        migrateTo("69");

        try (Connection connection = DriverManager.getConnection(url, "sa", "");
                Statement statement = connection.createStatement()) {
            assertThat(columnType(statement, "grade")).isEqualToIgnoringCase("BIGINT");
            assertThat(columnType(statement, "admin_class")).isEqualToIgnoringCase("BIGINT");
            assertThat(columnNullable(statement, "grade")).isEqualTo("YES");
            assertThat(columnNullable(statement, "admin_class")).isEqualTo("YES");

            statement.executeUpdate("update grade set dingtalk_dept_id = 9001 where id = " + seed.gradeA());
            assertThatThrownBy(() -> statement.executeUpdate(
                            "insert into grade (semester_id, name, sort_order, dingtalk_dept_id)"
                                    + " values (" + seed.semesterA() + ", '同届重复年级', 0, 9001)"))
                    .as("同一个学期内不允许两个年级绑定同一个家校部门")
                    .isInstanceOf(SQLException.class);

            statement.executeUpdate("insert into grade (semester_id, name, sort_order, dingtalk_dept_id)"
                    + " values (" + seed.semesterB() + ", '跨学期年级', 0, 9001)");
            assertThat(count(statement, "select count(*) from grade where dingtalk_dept_id = 9001"))
                    .as("同一个外部部门 id 可以出现在不同学期")
                    .isEqualTo(2);

            statement.executeUpdate("insert into grade (semester_id, name, sort_order, dingtalk_dept_id)"
                    + " values (" + seed.semesterA() + ", '未同步年级甲', 0, null)");
            statement.executeUpdate("insert into grade (semester_id, name, sort_order, dingtalk_dept_id)"
                    + " values (" + seed.semesterA() + ", '未同步年级乙', 0, null)");
            assertThat(count(statement,
                    "select count(*) from grade where semester_id = " + seed.semesterA()
                            + " and dingtalk_dept_id is null"))
                    .as("唯一索引必须允许多个 NULL")
                    .isEqualTo(2);

            statement.executeUpdate(
                    "update admin_class set dingtalk_dept_id = 7001 where id = " + seed.classA());
            assertThatThrownBy(() -> statement.executeUpdate(
                            "insert into admin_class"
                                    + " (semester_id, grade_id, name, student_count, dingtalk_dept_id)"
                                    + " values (" + seed.semesterA() + ", " + seed.gradeA()
                                    + ", '同届重复班级', 45, 7001)"))
                    .as("同一个学期内不允许两个行政班绑定同一个家校部门")
                    .isInstanceOf(SQLException.class);

            statement.executeUpdate("insert into admin_class"
                    + " (semester_id, grade_id, name, student_count, dingtalk_dept_id)"
                    + " values (" + seed.semesterB() + ", " + seed.gradeB()
                    + ", '跨学期班级', 45, 7001)");
            assertThat(count(statement, "select count(*) from admin_class where dingtalk_dept_id = 7001"))
                    .as("同一个外部部门 id 可以出现在不同学期的行政班")
                    .isEqualTo(2);

            statement.executeUpdate("insert into admin_class"
                    + " (semester_id, grade_id, name, student_count, dingtalk_dept_id)"
                    + " values (" + seed.semesterA() + ", " + seed.gradeA()
                    + ", '未同步班级甲', 45, null)");
            statement.executeUpdate("insert into admin_class"
                    + " (semester_id, grade_id, name, student_count, dingtalk_dept_id)"
                    + " values (" + seed.semesterA() + ", " + seed.gradeA()
                    + ", '未同步班级乙', 45, null)");
            assertThat(count(statement,
                    "select count(*) from admin_class where semester_id = " + seed.semesterA()
                            + " and dingtalk_dept_id is null"))
                    .as("行政班唯一索引同样必须允许多个 NULL")
                    .isEqualTo(2);
        }
    }

    private Seed seedSchool() throws Exception {
        try (Connection connection = DriverManager.getConnection(url, "sa", "");
                Statement statement = connection.createStatement()) {
            long semesterA = insertSemester(statement, "V69迁移学期A");
            long semesterB = insertSemester(statement, "V69迁移学期B");
            long gradeA = insertGrade(statement, semesterA, "V69一年级A");
            long gradeB = insertGrade(statement, semesterB, "V69一年级B");
            long classA = insertClass(statement, semesterA, gradeA, "V69一班A");
            long classB = insertClass(statement, semesterB, gradeB, "V69一班B");
            return new Seed(semesterA, semesterB, gradeA, gradeB, classA, classB);
        }
    }

    private long insertSemester(Statement statement, String name) throws Exception {
        statement.executeUpdate("insert into semester (name, start_date, end_date, is_current, created_at)"
                + " values ('" + name + "', DATE '2025-09-01', DATE '2026-01-20', false, CURRENT_TIMESTAMP)");
        return lastId(statement, "semester");
    }

    private long insertGrade(Statement statement, long semesterId, String name) throws Exception {
        statement.executeUpdate("insert into grade (semester_id, name, sort_order)"
                + " values (" + semesterId + ", '" + name + "', 0)");
        return lastId(statement, "grade");
    }

    private long insertClass(Statement statement, long semesterId, long gradeId, String name)
            throws Exception {
        statement.executeUpdate("insert into admin_class (semester_id, grade_id, name, student_count)"
                + " values (" + semesterId + ", " + gradeId + ", '" + name + "', 45)");
        return lastId(statement, "admin_class");
    }

    private long lastId(Statement statement, String table) throws Exception {
        try (ResultSet keys = statement.executeQuery("select max(id) from " + table)) {
            keys.next();
            return keys.getLong(1);
        }
    }

    private String columnType(Statement statement, String table) throws Exception {
        return column(statement, table, "data_type");
    }

    private String columnNullable(Statement statement, String table) throws Exception {
        return column(statement, table, "is_nullable");
    }

    private String column(Statement statement, String table, String field) throws Exception {
        try (ResultSet column = statement.executeQuery(
                "select " + field + " from information_schema.columns"
                        + " where table_name = '" + table + "' and column_name = 'dingtalk_dept_id'")) {
            assertThat(column.next()).as(table + ".dingtalk_dept_id 必须存在").isTrue();
            return column.getString(1);
        }
    }

    private long count(Statement statement, String sql) throws Exception {
        try (ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getLong(1);
        }
    }

    private void migrateTo(String version) {
        Flyway flyway = Flyway.configure()
                .dataSource(url, "sa", "")
                .locations("classpath:db/migration")
                .target(version == null ? MigrationVersion.LATEST : MigrationVersion.fromVersion(version))
                .load();
        flyway.migrate();
    }

    private record Seed(
            long semesterA, long semesterB, long gradeA, long gradeB, long classA, long classB) {}
}
