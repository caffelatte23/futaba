package io.github.caffelatte23.futaba.core.data

import android.content.SharedPreferences
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.lang.reflect.Proxy

/** Just enough of SharedPreferences for string get/put/remove; unit tests have no Android framework. */
private fun fakePrefs(values: MutableMap<String, String> = mutableMapOf()): SharedPreferences {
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
    fun sessionToStringHidesTheToken() {
        assertThat(Session("u1", "a@example.com", "secret-token").toString()).doesNotContain("secret-token")
    }
}
