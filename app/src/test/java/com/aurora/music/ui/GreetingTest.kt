package com.aurora.music.ui

import com.aurora.music.R
import com.aurora.music.ui.screens.home.greetingRes
import org.junit.Assert.assertEquals
import org.junit.Test

class GreetingTest {
    @Test fun theGreetingFollowsTheTimeOfDay() {
        val expected = mapOf(8 to R.string.greeting_morning, 13 to R.string.greeting_afternoon, 20 to R.string.text_good_evening_47f6d5, 2 to R.string.text_good_evening_47f6d5)
        assertEquals(expected, expected.mapValues { greetingRes(it.key) })
    }
}
