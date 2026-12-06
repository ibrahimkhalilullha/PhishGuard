package com.phishguard.app.gmail

import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException
import javax.mail.AuthenticationFailedException
import javax.mail.MessagingException

class ImapGmailTest {
    @Test fun wrongPasswordIsExplained() {
        val m = ImapGmail.describe(AuthenticationFailedException("[AUTHENTICATIONFAILED] Invalid credentials (Failure)"))
        assertTrue(m, m.contains("App Password") && m.contains("apppasswords"))
    }

    @Test fun normalPasswordIsExplained() {
        val m = ImapGmail.describe(AuthenticationFailedException("[ALERT] Application-specific password required"))
        assertTrue(m, m.contains("not your normal"))
    }

    @Test fun offlineIsExplained() {
        val m = ImapGmail.describe(MessagingException("connect failed", UnknownHostException("imap.gmail.com")))
        assertTrue(m, m.contains("internet"))
    }

    @Test fun wrappedVerifyErrorKeepsReadableText() {
        // verify() wraps the readable text in a MessagingException; describing it again must keep that text
        val inner = ImapGmail.describe(AuthenticationFailedException("Invalid credentials"))
        val m = GmailSync.describe(MessagingException(inner, AuthenticationFailedException("Invalid credentials")))
        assertTrue(m, m.contains("App Password"))
    }

    /** An id from the Gmail-API mode must be rejected before any connection is attempted. */
    @Test(expected = IllegalArgumentException::class)
    fun foreignMessageIdIsRejectedBeforeNetwork() {
        ImapGmail("someone@example.com", "abcdefghijklmnop").trash("18c2f0a9b7e4d123")
    }
}
