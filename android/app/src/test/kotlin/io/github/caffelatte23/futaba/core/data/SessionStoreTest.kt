package io.github.caffelatte23.futaba.core.data

import android.content.SharedPreferences
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.lang.reflect.Proxy

/** Just enough of SharedPreferences for string get/put/remove; unit tests have no Android framework. */
internal fun fakePrefs(
    values: MutableMap<String, String> = mutableMapOf(),
    afterApply: () -> Unit = {},
): SharedPreferences {
    val pending = mutableMapOf<String, String?>()
    lateinit var editor: SharedPreferences.Editor
    editor =
        Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { _, method, args ->
            when (method.name) {
                "putString" -> {
                    pending[args[0] as String] = args[1] as String?
                }

                "remove" -> {
                    pending[args[0] as String] = null
                }

                "apply", "commit" -> {
                    pending.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
                    pending.clear()
                    afterApply()
                }
            }
            if (method.returnType == SharedPreferences.Editor::class.java) editor else null
        } as SharedPreferences.Editor
    return Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getString" -> values[args[0] as String] ?: args[1]
            "edit" -> editor
            else -> null
        }
    } as SharedPreferences
}

class SessionStoreTest {
    @Test
    fun sessionIsReadableSynchronouslyAtStart() {
        val prefs = fakePrefs()
        SessionStore(prefs).save(Session("u1", "a@example.com", "tok"))
        // A new instance on the same preferences already holds the session before any coroutine runs.
        assertThat(SessionStore(prefs).session.value).isEqualTo(Session("u1", "a@example.com", "tok"))
    }

    @Test
    fun clearRemovesTheSession() {
        val prefs = fakePrefs()
        val store = SessionStore(prefs)
        store.save(Session("u1", "a@example.com", "tok"))
        store.clear()
        assertThat(store.session.value).isNull()
        assertThat(SessionStore(prefs).session.value).isNull()
    }

    @Test
    fun clearIfOnlyClearsTheSessionItWasGiven() {
        val store = SessionStore(fakePrefs())
        val old = Session("u1", "a@example.com", "old")
        val new = Session("u1", "a@example.com", "new")
        store.save(old)
        store.save(new)
        store.clearIf(old)
        assertThat(store.session.value).isEqualTo(new)
        store.clearIf(new)
        assertThat(store.session.value).isNull()
    }

    @Test
    fun aConditionalClearRacingASaveNeverRemovesTheNewSession() {
        val old = Session("u1", "a@example.com", "old")
        val new = Session("u1", "a@example.com", "new")
        repeat(300) {
            val prefs = fakePrefs()
            val store = SessionStore(prefs).also { it.save(old) }
            val threads = listOf(Thread { store.clearIf(old) }, Thread { store.save(new) })
            threads.forEach(Thread::start)
            threads.forEach(Thread::join)
            assertThat(store.session.value).isEqualTo(new)
            assertThat(SessionStore(prefs).session.value).isEqualTo(new)
        }
    }

    @Test
    fun concurrentSaveAndClearLeaveFlowAndPreferencesAgreeing() {
        val values = mutableMapOf<String, String>()
        lateinit var store: SessionStore
        var racer: Thread? = null
        var armed = false
        val prefs =
            fakePrefs(values) {
                if (armed) {
                    armed = false
                    // A clear() arriving while save() is between its write and its publication.
                    racer = Thread { store.clear() }.apply { start() }
                    racer.join(300)
                }
            }
        store = SessionStore(prefs)
        armed = true
        store.save(Session("u1", "a@example.com", "tok"))
        racer?.join()
        assertThat(store.session.value == null).isEqualTo(values.isEmpty())
        assertThat(SessionStore(prefs).session.value).isEqualTo(store.session.value)
    }

    @Test
    fun sessionToStringHidesTheToken() {
        assertThat(Session("u1", "a@example.com", "secret-token").toString()).doesNotContain("secret-token")
    }
}
