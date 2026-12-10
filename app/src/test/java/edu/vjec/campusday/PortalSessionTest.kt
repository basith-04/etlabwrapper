package edu.vjec.campusday

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class PortalSessionTest {
    private val studentUrl = "$portalOrigin/student/timetable"
    private val loginForm = """
        <form method="POST" action="/user/login">
          <input name="LoginForm[username]">
          <input name="LoginForm[password]" type="password">
        </form>
    """.trimIndent()

    @Test fun onlyFirstPartySignInTargetsCountAsLogin() {
        assertTrue(loginPath("/user/login"))
        assertTrue(loginPath("/user/login/"))
        assertFalse(loginPath("/student/login"))
        assertFalse(loginPath("/user/login-notice"))
        assertTrue(isLoginHtml(loginForm, studentUrl))
        assertFalse(isLoginHtml(loginForm.replace("/user/login", "/user/changePassword"), studentUrl))
        assertFalse(isLoginHtml(loginForm.replace("/user/login", "https://example.com/user/login"), studentUrl))
        assertFalse(isLoginHtml(loginForm.replace("LoginForm[username]", "code"), studentUrl))
        assertFalse(isLoginHtml("<form><input type=password></form>", studentUrl))
        assertFalse(isLoginHtml("<h1>Server unavailable</h1>", studentUrl))
    }

    @Test fun onlyAConfirmedLoginChallengeExpiresTheSession() {
        assertTrue(sessionNeedsSignIn { throw ExpiredSession() })
        assertFalse(sessionNeedsSignIn { })
        assertFalse(sessionNeedsSignIn { throw IOException("synthetic timeout") })
        assertFalse(sessionNeedsSignIn { throw ChangedMarkup() })
    }
}
