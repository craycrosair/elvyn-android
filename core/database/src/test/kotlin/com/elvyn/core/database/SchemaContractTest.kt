package com.elvyn.core.database

import org.junit.Assert.assertTrue
import org.junit.Test

class SchemaContractTest {
    @Test
    fun schemaContainsAllRequiredEntitiesAndProjectIsolationCheck() {
        val ddl = ElvynSchema.V1_STATEMENTS.joinToString("\n")
        val required = listOf(
            "CREATE TABLE IF NOT EXISTS app_settings",
            "CREATE TABLE IF NOT EXISTS projects",
            "CREATE TABLE IF NOT EXISTS project_instructions",
            "CREATE TABLE IF NOT EXISTS conversations",
            "CREATE TABLE IF NOT EXISTS messages",
            "CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts",
            "CREATE TABLE IF NOT EXISTS memories",
            "CREATE VIRTUAL TABLE IF NOT EXISTS memories_fts",
            "CREATE TABLE IF NOT EXISTS memory_sources",
            "CREATE TABLE IF NOT EXISTS memory_revisions",
            "CREATE TABLE IF NOT EXISTS memory_relations",
            "CREATE TABLE IF NOT EXISTS memory_extraction_queue",
            "CREATE TABLE IF NOT EXISTS decisions",
            "CREATE TABLE IF NOT EXISTS documents",
            "CREATE TABLE IF NOT EXISTS document_chunks",
            "CREATE VIRTUAL TABLE IF NOT EXISTS document_chunks_fts",
            "CREATE TABLE IF NOT EXISTS skills",
            "CREATE TABLE IF NOT EXISTS skill_versions",
            "CREATE TABLE IF NOT EXISTS agent_tasks",
            "CREATE TABLE IF NOT EXISTS agent_steps",
            "CREATE TABLE IF NOT EXISTS action_receipts",
            "CREATE TABLE IF NOT EXISTS approval_requests",
            "CREATE TABLE IF NOT EXISTS tool_calls",
            "CREATE TABLE IF NOT EXISTS model_registry",
            "CREATE TABLE IF NOT EXISTS model_installations",
            "CREATE TABLE IF NOT EXISTS audit_events",
        )
        for (item in required) {
            assertTrue("Missing DDL entity: $item", ddl.contains(item))
        }
        assertTrue(ddl.contains("scope = 'PROJECT' AND project_id IS NOT NULL"))
        assertTrue(ddl.contains("idempotency_key TEXT NOT NULL UNIQUE"))
        assertTrue(ddl.contains("'INCOMPLETE'"))
        assertTrue(ddl.contains("generation_diagnostics_json TEXT"))
        assertTrue("chats from before the new name must still be found", ElvynSchema.DATABASE_NAME == "elvyn_encrypted.db")
        assertTrue(ElvynSchema.SCHEMA_VERSION == 7)
        assertTrue(ElvynSchema.V1_TO_V2_MESSAGES_MIGRATION.any { it.startsWith("INSERT INTO messages_v2(rowid,") })
        assertTrue(ElvynSchema.V1_TO_V2_MESSAGES_MIGRATION.any { it == "DELETE FROM messages_fts" })
        assertTrue(ElvynSchema.V1_TO_V2_MESSAGES_MIGRATION.any { it.startsWith("INSERT INTO messages_fts(rowid,") })
        assertTrue(ElvynSchema.V1_TO_V2_MESSAGES_MIGRATION.any { it == "DROP TABLE messages" })
    }
}
