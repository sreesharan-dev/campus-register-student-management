package college.register;

import java.sql.*;
import java.util.*;

/** Staff-facing, fixed queries against the same pool used by the register. */
final class DatabaseViewer {
    private static final int PAGE_SIZE = 25;
    private record Source(String columns, String from, String order, boolean supportsRoll) { }
    private static final Map<String, Source> SOURCES = Map.of(
        "students", new Source("s.id, s.roll_no, s.full_name, s.department_code, s.semester, s.status",
            "students s", "s.roll_no", true),
        "marks", new Source("s.roll_no, s.full_name, m.subject, m.assessment, m.score, m.maximum",
            "marks m JOIN students s ON s.id = m.student_id", "s.roll_no, m.subject, m.assessment, m.id", true),
        "attendance", new Source("s.roll_no, s.full_name, a.class_date, a.state",
            "attendance a JOIN students s ON s.id = a.student_id", "a.class_date DESC, s.roll_no", true),
        "departments", new Source("code, name", "departments", "code", false),
        "staff_account", new Source("column_name, data_type",
            "information_schema.columns WHERE table_schema = 'PUBLIC' AND table_name = 'STAFF_ACCOUNT'",
            "ordinal_position", false)
    );
    record Page(List<String> columns, List<List<String>> rows, long total, long page,
                int pageSize, String sql, List<Object> parameters) { }

    private final Database db;
    DatabaseViewer(Database db) { this.db = db; }

    Page read(String table, String rollNumber, int requestedPage) throws SQLException {
        Source source = SOURCES.get(table);
        if (source == null) throw Problem.invalid("Choose a table from the list.");
        String roll = rollNumber.strip().toUpperCase(Locale.ROOT);
        if (roll.length() > 24) throw Problem.invalid("Use up to 24 characters for the roll number.");
        if (!roll.isEmpty() && !source.supportsRoll()) throw Problem.invalid("This table does not contain roll numbers.");

        String from = "\nFROM " + source.from();
        if (!roll.isEmpty()) from += "\nWHERE s.roll_no = ?";
        String sql = "SELECT " + source.columns() + from + "\nORDER BY " + source.order() + "\nLIMIT ? OFFSET ?";
        try (Connection c = db.open()) {
            c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            c.setAutoCommit(false);
            try (PreparedStatement count = c.prepareStatement("SELECT COUNT(*)" + from);
                 PreparedStatement select = c.prepareStatement(sql)) {
                List<Object> parameters = new ArrayList<>();
                if (!roll.isEmpty()) {
                    count.setString(1, roll);
                    parameters.add(roll);
                }
                long total;
                try (ResultSet rs = count.executeQuery()) { rs.next(); total = rs.getLong(1); }
                long pages = total == 0 ? 1 : (total - 1) / PAGE_SIZE + 1;
                long page = Math.min(requestedPage, pages);
                parameters.add(PAGE_SIZE);
                parameters.add((page - 1) * PAGE_SIZE);
                for (int i = 0; i < parameters.size(); i++) select.setObject(i + 1, parameters.get(i));

                List<String> columns = new ArrayList<>();
                List<List<String>> rows = new ArrayList<>();
                try (ResultSet rs = select.executeQuery()) {
                    ResultSetMetaData meta = rs.getMetaData();
                    for (int i = 1; i <= meta.getColumnCount(); i++) columns.add(meta.getColumnLabel(i));
                    while (rs.next()) {
                        List<String> row = new ArrayList<>(columns.size());
                        for (int i = 1; i <= columns.size(); i++) row.add(rs.getString(i));
                        rows.add(row);
                    }
                }
                c.commit();
                return new Page(columns, rows, total, page, PAGE_SIZE, sql, parameters);
            } catch (SQLException | RuntimeException e) { c.rollback(); throw e; }
        }
    }
}
