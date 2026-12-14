package dev.ocodex

import androidx.test.core.app.ApplicationProvider
import dev.ocodex.engine.ProjectSpace
import dev.ocodex.engine.ProjectStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v5.2.0 Project spaces: the registry must survive process death and never let
 * two projects share one folder name or a session keep a stale binding.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ProjectStoreTest {

  private fun store(): ProjectStore = ProjectStore(ApplicationProvider.getApplicationContext())

  private fun project(
      id: String,
      name: String,
      sessionId: String = "",
  ): ProjectSpace =
      ProjectSpace(
          id = id,
          name = name,
          dirPath = "/data/user/0/dev.ocodex/files/home/projects/$name",
          sessionId = sessionId,
          createdAtMs = 1700000000000L,
      )

  @Test
  fun add_then_load_roundTripsAcrossInstances() {
    store().add(project("prj_1", "calc-android", sessionId = "ses_9"))
    // A brand-new instance simulates a process restart.
    val loaded = store().load()
    assertEquals(1, loaded.size)
    assertEquals("prj_1", loaded[0].id)
    assertEquals("calc-android", loaded[0].name)
    assertEquals("ses_9", loaded[0].sessionId)
  }

  @Test
  fun add_replacesEntryWithSameId() {
    store().add(project("prj_1", "calc-android"))
    store().add(project("prj_1", "calc-android", sessionId = "ses_1"))
    val loaded = store().load()
    assertEquals(1, loaded.size)
    assertEquals("ses_1", loaded[0].sessionId)
  }

  @Test
  fun updateSessionId_onlyTouchesTargetProject() {
    store().add(project("prj_1", "alpha"))
    store().add(project("prj_2", "beta"))
    store().updateSessionId("prj_1", "ses_a")
    val loaded = store().load()
    assertEquals("ses_a", loaded.first { it.id == "prj_1" }.sessionId)
    assertEquals("", loaded.first { it.id == "prj_2" }.sessionId)
  }

  @Test
  fun clearSessionFor_unbindsEveryProjectBoundToThatChat() {
    store().add(project("prj_1", "alpha", sessionId = "ses_x"))
    store().add(project("prj_2", "beta", sessionId = "ses_x"))
    store().add(project("prj_3", "gamma", sessionId = "ses_y"))
    store().clearSessionFor("ses_x")
    val loaded = store().load()
    assertEquals("", loaded.first { it.id == "prj_1" }.sessionId)
    assertEquals("", loaded.first { it.id == "prj_2" }.sessionId)
    // The unrelated project keeps its binding.
    assertEquals("ses_y", loaded.first { it.id == "prj_3" }.sessionId)
  }

  @Test
  fun remove_deletesOnlyRequestedProject() {
    store().add(project("prj_1", "alpha"))
    store().add(project("prj_2", "beta"))
    store().remove("prj_1")
    val loaded = store().load()
    assertEquals(listOf("prj_2"), loaded.map { it.id })
  }

  @Test
  fun sanitizeProjectName_filesystemSafe() {
    assertEquals("my-app", ProjectStore.sanitizeProjectName("  my app "))
    assertEquals("Calc-v2", ProjectStore.sanitizeProjectName("Calc v2"))
    // Path traversal separators become dashes; dots are kept (safe inside one folder).
    assertEquals("..-a-b", ProjectStore.sanitizeProjectName("../a/b"))
    assertFalse(ProjectStore.sanitizeProjectName("../../etc").contains("/"))
    assertFalse(ProjectStore.sanitizeProjectName("../../etc").startsWith("-"))
    assertEquals("", ProjectStore.sanitizeProjectName("///"))
    // Dot-only names would resolve to parent folders — refused.
    assertEquals("", ProjectStore.sanitizeProjectName(".."))
    assertEquals("", ProjectStore.sanitizeProjectName("."))
    // Dashes from sanitization are trimmed so the name stays a valid folder.
    assertEquals("a", ProjectStore.sanitizeProjectName("--a--"))
    // Length cap keeps folder names sane.
    assertEquals(40, ProjectStore.sanitizeProjectName("x".repeat(80)).length)
  }

  @Test
  fun load_onCorruptFile_returnsEmptyInsteadOfCrashing() {
    val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    java.io.File(context.filesDir, "projects_v1.json").writeText("not json at all")
    assertTrue(store().load().isEmpty())
  }
}
