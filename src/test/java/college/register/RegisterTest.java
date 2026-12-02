package college.register;

import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class RegisterTest {
    @TempDir Path files;
    private Database db;
    private StudentRepository students;
    private AcademicRepository academics;
    private final StudentRepository.Draft draft = new StudentRepository.Draft("CSE-17","Test Student","CSE",3,"","Active");

    @BeforeEach void open() throws Exception {
        db = new Database(files);
        students = new StudentRepository(db);
        academics = new AcademicRepository(db);
    }
    @AfterEach void close() { db.close(); }

    @Test void databaseViewerShowsSavedMarksAndAttendance() throws Exception {
        DatabaseViewer viewer = new DatabaseViewer(db);
        assertEquals(0, viewer.read("students", "", 1).total());
        students.demo();
        var marks = viewer.read("marks", " cse24-001 ", 1);
        assertEquals(List.of("CSE24-001", "Aarohi Reddy", "Advanced Java", "Practical 1", "27.00", "30.00"),
            marks.rows().get(0));
        assertEquals("Present", viewer.read("attendance", "CSE24-001", 1).rows().get(0).get(3));
        long id = Long.parseLong(viewer.read("students", "CSE24-001", 1).rows().get(0).get(0));
        students.delete(id, 1);
        assertEquals(0, viewer.read("marks", "CSE24-001", 1).total());
        assertEquals(0, viewer.read("attendance", "CSE24-001", 1).total());
    }

    @Test void databaseViewerPagesRowsAndShowsOnlyAccountColumnDefinitions() throws Exception {
        DatabaseViewer viewer = new DatabaseViewer(db);
        for (int i = 0; i < 27; i++)
            students.save(null, new StudentRepository.Draft("CSE-" + i, "Sample " + i, "CSE", 3, "", "Active"), 0);
        var first = viewer.read("students", "", 1);
        var last = viewer.read("students", "", Integer.MAX_VALUE);
        assertEquals(25, first.rows().size());
        assertEquals(2, last.page());
        assertEquals(2, last.rows().size());
        assertEquals(27, last.total());
        assertEquals(List.of("COLUMN_NAME", "DATA_TYPE"), viewer.read("staff_account", "", 1).columns());
        assertEquals(3, viewer.read("staff_account", "", 1).total());
        assertThrows(Problem.class, () -> viewer.read("unknown", "", 1));
    }

    @Test void duplicateRollAndStaleEditsAreRejected() throws Exception {
        long id = students.save(null, draft, 0);
        assertEquals(409, assertThrows(Problem.class, () -> students.save(null, draft, 0)).status);
        students.save(id, draft, 1);
        assertEquals(409, assertThrows(Problem.class, () -> students.save(id, draft, 1)).status);
        assertEquals(409, assertThrows(Problem.class, () -> students.delete(id, 1)).status);
        try (Connection c = db.open()) { assertEquals(2, StudentRepository.find(c, id).version()); }
    }

    @Test void attendanceDistinguishesUnmarkedAndAbsentAndRejectsStaleChanges() throws Exception {
        long id = students.save(null, draft, 0);
        JsonObject day = new JsonObject();
        day.addProperty("date", LocalDate.now().toString());
        day.addProperty("previous", ""); day.addProperty("state", "Present");
        academics.setAttendance(id, day);
        academics.setAttendance(id, day); // A retry of the same request is safe.
        day.addProperty("state", "Absent");
        assertEquals(409, assertThrows(Problem.class, () -> academics.setAttendance(id, day)).status);
        day.addProperty("previous", "Present");
        academics.setAttendance(id, day);
        assertEquals("Absent", academics.roster(LocalDate.now(), "CSE", 3).get(0).state());
        day.addProperty("previous", "Absent"); day.addProperty("state", "");
        academics.setAttendance(id, day);
        assertEquals(0, academics.profile(id).get("markedDays"));
    }

    @Test void marksAndAttendanceSurviveReopenAndCascadeOnDelete() throws Exception {
        long id = students.save(null, draft, 0);
        JsonObject mark = new JsonObject();
        mark.addProperty("subject", "Java"); mark.addProperty("assessment", "Lab");
        mark.addProperty("score", 0); mark.addProperty("maximum", 30);
        academics.saveMark(id, null, mark);
        assertEquals(409, assertThrows(Problem.class, () -> academics.saveMark(id, null, mark)).status);
        JsonObject day = new JsonObject();
        day.addProperty("date", LocalDate.now().toString()); day.addProperty("state", "Present"); day.addProperty("previous", "");
        academics.setAttendance(id, day);
        db.close();
        open();
        assertEquals(1, academics.profile(id).get("markedDays"));
        assertEquals(1, ((java.util.List<?>)academics.profile(id).get("marks")).size());
        students.delete(id, 1);
        try (Connection c = db.open(); var st = c.createStatement()) {
            for (String table : java.util.List.of("students","marks","attendance")) {
                try (var r = st.executeQuery("SELECT COUNT(*) FROM " + table)) { r.next(); assertEquals(0, r.getInt(1)); }
            }
        }
    }
}
