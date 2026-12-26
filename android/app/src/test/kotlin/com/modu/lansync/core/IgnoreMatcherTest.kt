package com.modu.lansync.core

import java.io.File
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Test

class IgnoreMatcherTest {
  @Serializable private data class Case(val path: String, val dir: Boolean, val ignored: Boolean)
  @Serializable private data class Vectors(val patterns: List<String>, val cases: List<Case>)

  @Test fun sameAsServer() {
    val v = AppJson.decodeFromString<Vectors>(File("../../shared/ignore_vectors.json").readText())
    val m = IgnoreMatcher(v.patterns)
    for (c in v.cases) assertEquals("${c.path} dir=${c.dir}", c.ignored, m.matches(c.path, c.dir))
  }
}
