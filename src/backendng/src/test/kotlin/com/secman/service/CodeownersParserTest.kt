package com.secman.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** CODEOWNERS parsing and owner choice (contract rules R12 and R13). */
class CodeownersParserTest {

    @Test
    fun `comments, blank lines, escaped spaces and invalid tokens`() {
        val rules = CodeownersParser.parse("# header\n\n*.md  @Docs  # trailing\n/a\\ b/ team@corp.example not-an-owner @org/Team\n")
        assertThat(rules.map { it.pattern }).containsExactly("*.md", "/a\\ b/")
        assertThat(rules[0].owners).containsExactly("@docs")
        assertThat(rules[1].owners).containsExactly("team@corp.example", "@org/team")
    }

    @Test
    fun `the last catch-all decides even when it names nobody`() {
        val rules = CodeownersParser.parse("* a@corp.example\n/src b@corp.example\n/** \n")
        assertThat(CodeownersParser.selectOwners(rules)).isEqualTo(emptyList<String>() to "codeowners.catch_all")
    }

    @Test
    fun `without a catch-all the two most frequent owners are used, ties by token`() {
        val rules = CodeownersParser.parse("/a z@corp.example\n/b z@corp.example a@corp.example\n/c a@corp.example y@corp.example\n/d y@corp.example\n")
        assertThat(CodeownersParser.selectOwners(rules)).isEqualTo(listOf("a@corp.example", "y@corp.example") to "codeowners.most_frequent")
    }

    @Test
    fun `team and login tokens are listed for the collectors`() {
        val rules = CodeownersParser.parse("* @acme/platform @alice\n/x @acme/platform @bob\n")
        assertThat(CodeownersParser.teamTokens(rules)).containsExactly("acme/platform")
        assertThat(CodeownersParser.loginTokens(rules)).containsExactly("alice", "bob")
    }

    @Test
    fun `the rule count is bounded`() {
        val text = (1..6000).joinToString("\n") { "/p$it a@corp.example" }
        assertThat(CodeownersParser.parse(text)).hasSize(CodeownersParser.MAX_RULES)
    }
}
