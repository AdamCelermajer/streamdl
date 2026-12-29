package dev.streamdl.app.desktop

import dev.streamdl.app.bridge.CoreException
import dev.streamdl.app.bridge.Profile
import dev.streamdl.app.core.FakeCore
import dev.streamdl.app.platform.KeyValueStore
import dev.streamdl.app.ui.account.Profiles
import dev.streamdl.app.ui.account.pictureOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfilesStateTest {
    private class Prefs : KeyValueStore {
        val all = HashMap<String, Any?>()
        override fun getString(key: String) = all[key] as String?
        override fun putString(key: String, value: String?) { all[key] = value }
        override fun getBoolean(key: String, default: Boolean) = all[key] as Boolean? ?: default
        override fun putBoolean(key: String, value: Boolean) { all[key] = value }
    }

    @Test
    fun `a start in a profile with a PIN is locked before the core has said so`() = runBlocking {
        val (core, prefs, scope) = Triple(FakeCore(), Prefs(), CoroutineScope(Dispatchers.Default))
        val first = Profiles(scope, prefs)
        assertFalse(first.locked.value)
        core.startWithPin()
        first.read(core)
        assertTrue(first.locked.value)

        val second = Profiles(scope, prefs)
        assertTrue(second.locked.value)
        core.switchProfile(core.pinNeeded()!!.id, "1234")
        second.read(core)
        assertFalse(second.locked.value)
        assertEquals("Sam", second.state.value.open?.name)

        // In one without a PIN the next start is open at once.
        core.switchProfile(core.profiles().first { it.name == "Kids" }.id, null)
        second.read(core)
        assertFalse(Profiles(scope, prefs).locked.value)
    }

    @Test
    fun `a profile with a PIN is asked for it, and never when it is not in the plan`() {
        val profiles = Profiles(CoroutineScope(Dispatchers.Default), Prefs())
        fun one(pin: Boolean, open: Boolean = false) = Profile("a", "A", null, null, main = false, needsPin = pin, managesAddons = true, locked = false, open = open)
        profiles.choose(one(pin = true, open = true))
        assertNull(profiles.asked.value)
        profiles.choose(one(pin = true))
        assertEquals("a", profiles.asked.value)
    }

    @Test
    fun `why the list did not come is said, but not without a network`() = runBlocking {
        val profiles = Profiles(this, Prefs())
        profiles.refresh { throw CoreException.Network("offline") }
        yield()
        assertNull(profiles.state.value.problem)
        profiles.refresh { throw CoreException.Auth("Session does not exist") }
        yield()
        assertTrue(profiles.state.value.problem != null)
    }

    @Test
    fun `the pictures of a profile`() {
        fun one(picture: String?, avatar: Int?) = pictureOf(Profile("a", "A", picture, avatar, main = false, needsPin = false, managesAddons = true, locked = false, open = false))
        assertEquals("https://p.example/1", one("https://p.example/1", 3))
        assertEquals("https://www.stremio.com/images/avatars/avatar-3.png", one(null, 3))
        assertNull(one(null, 12))
        assertNull(one(null, null))
    }
}
