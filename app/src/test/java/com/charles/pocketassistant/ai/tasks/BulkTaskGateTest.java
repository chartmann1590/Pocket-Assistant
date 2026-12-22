package com.charles.pocketassistant.ai.tasks;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.lang.reflect.Method;

/**
 * Round-4d gate restoration.
 *
 * The gate (AssistantViewModel.isBulkTaskIntent / allowCreate) decides which
 * task commands bypass the confirm-before-execute path. On 6097407 the
 * BulkTaskGateTest.kt file was deleted, leaving the gate untested. This test
 * pins the exact sentences from the round brief (verbatim, accents intact)
 * plus must-miss questions/help/chat.
 *
 * Known limitation (flagged for next round, NOT fixed here): commands the gate
 * misses fall through to Q&A, where autoExecuteActions can still create tasks
 * with no preview. This test only covers the gate itself.
 */
public class BulkTaskGateTest {

    private static boolean isBulk(String text) throws Exception {
        Method m = Class.forName("com.charles.pocketassistant.ui.AssistantViewModel$Companion")
                .getMethod("isBulkTaskIntent", String.class);
        // Companion is an object; get the INSTANCE field via a static accessor.
        Object companion = Class.forName("com.charles.pocketassistant.ui.AssistantViewModel")
                .getField("Companion").get(null);
        return (Boolean) m.invoke(companion, text);
    }

    // ------------------------------------------------------------------
    // Must MATCH (bulk task commands) — verbatim from the round brief
    // ------------------------------------------------------------------

    @Test
    public void matchesSpanishBulkCommands() throws Exception {
        assertTrue("crea dos tareas para mañana",
                isBulk("crea dos tareas para mañana"));
        assertTrue("corre todos los eventos anuales una semana más tarde",
                isBulk("corre todos los eventos anuales una semana más tarde"));
        assertTrue("añade una nota a las tareas del gimnasio",
                isBulk("añade una nota a las tareas del gimnasio"));
        assertTrue("borra las tareas viejas del gimnasio",
                isBulk("borra las tareas viejas del gimnasio"));
    }

    @Test
    public void matchesEnglishBulkCommands() throws Exception {
        assertTrue("create two tasks for tomorrow",
                isBulk("create two tasks for tomorrow"));
        assertTrue("add a note to the gym tasks",
                isBulk("add a note to the gym tasks"));
        assertTrue("delete old tasks from the gym",
                isBulk("delete old tasks from the gym"));
        assertTrue("move all annual events one week later",
                isBulk("move all annual events one week later"));
    }

    // ------------------------------------------------------------------
    // Round-4m defect 2: reopen/uncomplete phrasing must pass the gate
    // ------------------------------------------------------------------

    @Test
    public void matchesReopenBulkCommands() throws Exception {
        assertTrue("reopen all R4Zebra tasks",
                isBulk("reopen all R4Zebra tasks"));
        assertTrue("mark all R4Zebra tasks as not done",
                isBulk("mark all R4Zebra tasks as not done"));
        // The gate requires a group cue (quantifier+noun or bare plural), so
        // singular single-task phrasing stays out of the bulk path by design
        // (same rule as "create a task for tomorrow" in missesSingleTaskCommand).
        assertTrue("uncomplete all R4RingTest tasks",
                isBulk("uncomplete all R4RingTest tasks"));
        assertTrue("reabre todas las tareas de R4Zebra",
                isBulk("reabre todas las tareas de R4Zebra"));
        assertTrue("desmarca todas las tareas completadas",
                isBulk("desmarca todas las tareas completadas"));
    }

    // ------------------------------------------------------------------
    // Must NOT match (single-task / question / help / chat)
    // ------------------------------------------------------------------

    @Test
    public void missesSingleTaskCommand() throws Exception {
        assertFalse("create a task for tomorrow",
                isBulk("create a task for tomorrow"));
        assertFalse("add a note to my list",
                isBulk("add a note to my list"));
        // Round-4m: singular reopen phrasing has no group cue, so it stays out
        // of the bulk path (consistent with the single-task rule above).
        assertFalse("uncomplete the R4RingTest task",
                isBulk("uncomplete the R4RingTest task"));
    }

    @Test
    public void missesQuestionsHelpAndChat() throws Exception {
        assertFalse("what tasks do I have?",
                isBulk("what tasks do I have?"));
        assertFalse("how do I create a task?",
                isBulk("how do I create a task?"));
        assertFalse("help",
                isBulk("help"));
        assertFalse("hello",
                isBulk("hello"));
        assertFalse("what is the weather",
                isBulk("what is the weather"));
    }
}