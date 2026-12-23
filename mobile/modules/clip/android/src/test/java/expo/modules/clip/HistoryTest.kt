package expo.modules.clip

import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryTest {
  private val now = 1_800_000_000_000L
  private val day = 24 * 60 * 60_000L
  private fun entry(id: String, age: Long, hash: String = id, size: Long = 1) =
    Entry(id, "Text", "text/plain", null, now - age, id, size, hash)
  private fun kept(vararg entries: Entry) = trim(entries.toList(), now).map { it.id }

  @Test fun newestFirst() = assertEquals(listOf("b", "a"), kept(entry("a", 2), entry("b", 1)))
  @Test fun aRepeatedCopyMovesUp() =
    assertEquals(listOf("new", "other"), kept(entry("old", 3, "same"), entry("other", 2), entry("new", 1, "same")))
  @Test fun dropsAfterAWeek() = assertEquals(listOf("a"), kept(entry("a", 7 * day - 1), entry("b", 7 * day)))
  @Test fun keeps100() = assertEquals(100, trim(List(120) { entry("$it", it.toLong()) }, now).size)
  @Test fun dropsTheOldestWhenFull() {
    val mb = 1024L * 1024
    assertEquals(listOf("a", "b"), kept(entry("a", 1, size = 100 * mb), entry("b", 2, size = 100 * mb), entry("c", 3, size = 1)))
  }
}
