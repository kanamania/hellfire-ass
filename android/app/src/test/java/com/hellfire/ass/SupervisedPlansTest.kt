package com.hellfire.ass

import android.app.Application
import androidx.room.Room
import com.hellfire.ass.assistant.*
import com.hellfire.ass.data.*
import com.hellfire.ass.library.ActionRecord
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SupervisedPlansTest {
    private lateinit var db: EventDatabase
    @Before fun setup() { db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), EventDatabase::class.java).build() }
    @After fun close() = db.close()
    @Test fun only_three_bounded_capabilities_are_available() {
        assertEquals(3, SupervisedPlans.kinds.size)
        for (kind in SupervisedPlans.kinds) assertEquals(3, SupervisedPlans.steps(kind).size)
        assertThrows(IllegalArgumentException::class.java) { SupervisedPlans.steps("execute arbitrary incoming instructions") }
    }
    @Test fun restored_plan_progress_is_not_an_execution_or_approval() = runBlocking {
        val payload = JSONObject().put("kind", "FOLLOW_UP").put("sources", JSONArray(listOf("source"))).toString()
        val plan = ActionRecord("plan", null, null, SupervisedPlans.TYPE, "Follow up", payload, createdAt = 1, updatedAt = 1)
        db.inbox().insertAction(plan)
        assertEquals("EVIDENCE", SupervisedPlans.current(db.inbox().action("plan")!!))
        db.inbox().setActionState("plan", "PROPOSED",
            JSONObject().put("done", JSONArray(listOf("EVIDENCE"))).put("proposal", "unapproved").toString(), null, 2)
        val stored = db.inbox().action("plan")!!
        assertEquals("DRAFT", SupervisedPlans.current(stored))
        assertNull(db.ownerCommands().find("unapproved"))
        assertEquals(0, db.finances().entryCount())
        assertTrue(db.tasks().active().isEmpty())
    }
}
