package app.shilex.android.notify

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationClassifierTest {
    private fun seen(
        pkg: String,
        app: String,
        title: String,
        text: String,
        hasMessagingStyle: Boolean = false,
        category: String = "",
    ) = Seen(
        packageName = pkg,
        app = app,
        title = title,
        text = text,
        atMillis = 0L,
        category = category,
        hasMessagingStyle = hasMessagingStyle,
    )

    @Test
    fun classifiesInstagramEventsInsteadOfMessages() {
        val cases = listOf(
            seen("com.instagram.android", "Instagram", "Instagram", "rahul_123 started a live video.") to NotificationEventType.LIVE,
            seen("com.instagram.android", "Instagram", "priya", "commented: Awesome photo!") to NotificationEventType.COMMENT,
            seen("com.instagram.android", "Instagram", "Instagram", "amit replied to your comment: Thanks!") to NotificationEventType.COMMENT_REPLY,
            seen("com.instagram.android", "Instagram", "Instagram", "neha liked your reel.") to NotificationEventType.REEL_LIKE,
            seen("com.instagram.android", "Instagram", "Instagram", "rohan liked your story.") to NotificationEventType.STORY_LIKE,
            seen("com.instagram.android", "Instagram", "Instagram", "sneha liked your post.") to NotificationEventType.POST_LIKE,
            seen("com.instagram.android", "Instagram", "Instagram", "vikram requested to follow you.") to NotificationEventType.FOLLOW_REQUEST,
            seen("com.instagram.android", "Instagram", "Instagram", "vikram accepted your follow request.") to NotificationEventType.FOLLOW_REQUEST_ACCEPT,
            seen("com.instagram.android", "Instagram", "Instagram", "ananya started following you.") to NotificationEventType.NEW_FOLLOWER,
            seen("com.instagram.android", "Instagram", "Instagram", "kiran invited you to collaborate on a post.") to NotificationEventType.COLLABORATION,
            seen("com.instagram.android", "Instagram", "Instagram", "dev mentioned you in a story.") to NotificationEventType.MENTION,
            seen("com.instagram.android", "Instagram", "Instagram", "pooja tagged you in a photo.") to NotificationEventType.TAG,
            seen("com.instagram.android", "Instagram", "meera", "replied to your story: Nice!") to NotificationEventType.STORY_REPLY,
            seen("com.instagram.android", "Instagram", "aryan", "sent a reel") to NotificationEventType.REPOST_SHARE,
        )
        cases.forEach { (note, expected) ->
            val result = NotificationClassifier.classify(note)
            assertEquals("Expected $expected for '${note.text}'", expected, result.type)
            val spoken = NotificationClassifier.announcement(result.type, result.actor, note.app)
            assertFalse("Should not call ${result.type} a message: $spoken", spoken.contains("ka message"))
        }
    }

    @Test
    fun extractsActorWhenAppNameIsTitle() {
        val reelLike = NotificationClassifier.classify(
            seen("com.instagram.android", "Instagram", "Instagram", "neha_k liked your reel."),
        )
        assertEquals("Neha K", reelLike.actor)
        assertEquals(
            "Instagram par Neha K ne aapki reel like ki hai.",
            NotificationClassifier.announcement(reelLike.type, reelLike.actor, reelLike.app),
        )
    }

    @Test
    fun cleansStylizedUsernamesForNaturalSpeech() {
        assertEquals("Rahul", NotificationClassifier.cleanDisplayName("___rahul___"))
        assertEquals("Priya", NotificationClassifier.cleanDisplayName("🔥✨__priya_99__✨🔥"))
        assertEquals("Rohan Patil", NotificationClassifier.cleanDisplayName("rohan--patil__07"))
        assertEquals("Amit Sharma", NotificationClassifier.cleanDisplayName("AmitSharma"))
        assertEquals("Rahul", NotificationClassifier.cleanDisplayName("𝓡𝓪𝓱𝓾𝓵_1234"))
        assertEquals("Kiran", NotificationClassifier.cleanDisplayName("ᴋɪʀᴀɴ___"))
        assertEquals("Rahul", NotificationClassifier.cleanDisplayName("RAHUL"))
        assertEquals("राहुल शर्मा", NotificationClassifier.cleanDisplayName("✨राहुल_शर्मा___"))
        assertEquals("Instagram", NotificationClassifier.cleanDisplayName("____🔥✨", fallback = "Instagram"))
        assertEquals("+919876543210", NotificationClassifier.cleanDisplayName("+919876543210"))
    }

    @Test
    fun worksAcrossOtherAppsToo() {
        assertEquals(
            NotificationEventType.LIVE,
            NotificationClassifier.classify(seen("com.google.android.youtube", "YouTube", "Tech Channel", "is live now!")).type,
        )
        assertEquals(
            NotificationEventType.COMMENT,
            NotificationClassifier.classify(seen("com.google.android.youtube", "YouTube", "Rahul", "commented on your video")).type,
        )
        assertEquals(
            NotificationEventType.FRIEND_REQUEST_ACCEPT,
            NotificationClassifier.classify(seen("com.facebook.katana", "Facebook", "Facebook", "Amit accepted your friend request.")).type,
        )
        assertEquals(
            NotificationEventType.MENTION,
            NotificationClassifier.classify(seen("com.twitter.android", "X", "Dev", "mentioned you in a post")).type,
        )
        assertEquals(
            NotificationEventType.COLLABORATION,
            NotificationClassifier.classify(seen("com.linkedin.android", "LinkedIn", "Priya", "invited you to collaborate")).type,
        )
        assertEquals(
            NotificationEventType.NEW_FOLLOWER,
            NotificationClassifier.classify(seen("com.instagram.barcelona", "Threads", "Threads", "kabir started following you.")).type,
        )
        assertEquals(
            NotificationEventType.MESSAGE,
            NotificationClassifier.classify(seen("com.instagram.android", "Instagram", "Priya", "Hi bhai", hasMessagingStyle = true)).type,
        )
        assertEquals(
            NotificationEventType.MESSAGE,
            NotificationClassifier.classify(seen("com.instagram.android", "Instagram", "Priya", "sent you a message")).type,
        )
    }

    @Test
    fun triageIncludesExactSocialTypeAndStillHidesOtps() {
        val item = Triage.classify(
            seen("com.instagram.android", "Instagram", "Instagram", "rohan liked your reel."),
        )
        assertEquals(Triage.Kind.Needs, item.kind)
        assertTrue(item.line.contains("reel like"))

        val otp = Triage.classify(
            seen("com.instagram.android", "Instagram", "Instagram", "Your login code is 987654."),
        )
        assertEquals(Triage.Kind.Code, otp.kind)
        assertFalse(otp.line.contains("987654"))
    }
}
