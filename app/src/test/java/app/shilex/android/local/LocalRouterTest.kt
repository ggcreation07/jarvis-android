package app.shilex.android.local

import app.shilex.android.local.LocalCommand.Alarm
import app.shilex.android.local.LocalCommand.Media
import app.shilex.android.local.LocalCommand.Mute
import app.shilex.android.local.LocalCommand.OpenApp
import app.shilex.android.local.LocalCommand.SetBrightness
import app.shilex.android.local.LocalCommand.SetVolume
import app.shilex.android.local.LocalCommand.StepBrightness
import app.shilex.android.local.LocalCommand.StepVolume
import app.shilex.android.local.LocalCommand.Timer
import app.shilex.android.local.LocalCommand.Torch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalRouterTest {
    private fun check(expected: LocalCommand?, vararg phrases: String) =
        phrases.forEach { assertEquals(it, expected, LocalRouter.match(it)) }

    @Test
    fun opensAppsInEnglishAndHinglish() {
        check(OpenApp("youtube"), "Hey Jarvis, YouTube kholo.", "open YouTube", "YouTube open karo", "youtube khol do")
        check(OpenApp("calendar"), "Calendar open karo", "open the calendar app")
        check(OpenApp("google maps"), "Google Maps kholo")
        check(OpenApp("camera"), "camera chalu karo", "launch camera")
    }

    @Test
    fun volume() {
        check(SetVolume(30), "Volume 30 percent kar do.", "volume 30%", "set volume to 30")
        check(SetVolume(100), "volume full kar do", "volume max")
        check(StepVolume(true), "volume badhao", "volume up", "awaaz tez karo")
        check(StepVolume(false), "volume kam karo", "lower the volume", "awaaz dheere karo")
        check(Mute(true), "Phone mute karo.", "mute", "volume mute kar do", "silent mode")
        check(Mute(false), "unmute", "phone unmute karo")
    }

    @Test
    fun brightness() {
        check(SetBrightness(100), "brightness full karo", "briteness full karo", "brightness max kar do")
        check(SetBrightness(45), "brightness 45%", "set brightness to 45")
        check(SetBrightness(50), "brightness half kar do")
        check(StepBrightness(true), "brightness badhao", "brightness up", "screen light badhao")
        check(StepBrightness(false), "brightness kam karo", "brightness down", "lower the brightness")
    }

    @Test
    fun mediaAndTorch() {
        check(Media(MediaKey.Pause), "Music pause kar do.", "pause", "gaana band karo", "stop music")
        check(Media(MediaKey.Play), "resume", "gaana chalao", "play music")
        check(Media(MediaKey.Next), "next song", "agla gaana", "skip song")
        check(Media(MediaKey.Previous), "previous song", "pichla gaana")
        check(Torch(true), "Flashlight on karo.", "torch jalao", "turn on the flashlight")
        check(Torch(false), "torch band karo", "flashlight off")
    }

    @Test
    fun clockAndStatus() {
        check(LocalCommand.Time, "what's the time", "kitne baje hai", "time kya hua")
        check(LocalCommand.Date, "aaj ki date kya hai", "what day is it today")
        check(LocalCommand.Battery, "kitni battery hai", "battery level", "is my phone charging")
        check(Timer(300), "5 minute ka timer laga do", "set a timer for 5 minutes")
        check(Timer(5_400), "timer for 1 hour 30 minutes")
        check(Alarm(6, 30, Period.Am), "alarm at 6:30 a.m.", "subah 6:30 ka alarm")
        check(Alarm(7, 0, Period.Pm), "shaam 7 baje ka alarm")
        check(Alarm(6, 0, null), "6 baje ka alarm laga do")
        check(Alarm(18, 15, null), "alarm for 18:15")
        check(LocalCommand.Stop, "stop", "bas", "ruk jao", "never mind")
    }

    @Test
    fun leavesTheRestToGemini() {
        assertNull(LocalRouter.match("play despacito"))
        assertNull(LocalRouter.match("open WhatsApp and message Rahul I'm late"))
        assertNull(LocalRouter.match("call mom"))
        assertNull(LocalRouter.match("what's the time in London"))
        assertNull(LocalRouter.match("turn on battery saver"))
        assertNull(LocalRouter.match("cancel my alarm"))
        assertNull(LocalRouter.match("open ChatGPT and start voice"))
        assertNull(LocalRouter.match("explain quantum computing"))
        assertNull(LocalRouter.match("torch"))
        assertNull(LocalRouter.match(""))
    }

    @Test
    fun understandsTheOfflineRecognisersSpelling() {
        // What Vosk's Indian-English model wrote for Hinglish phrases (Mac test, 2026-11-03).
        check(OpenApp("youtube"), "youtube call or", "youtube collar")
        check(OpenApp("calendar"), "calendar open car or")
        check(OpenApp("whatsapp"), "the open what's up")
        check(Torch(true), "flashlight on car or")
        check(Torch(false), "flashlight of cairo") // phone test, Indian English voice
        check(Media(MediaKey.Pause), "music pause car do")
        check(SetVolume(30), "volume thirty percent car do")
        check(SetVolume(45), "set the volume to forty five percent")
        check(Timer(300), "set a timer for five minutes")
        check(Alarm(6, 30, Period.Am), "set an alarm for six thirty am")
        check(LocalCommand.Battery, "kidney battery higher")
        check(LocalCommand.Time, "what time is it")
    }

    @Test
    fun spokenNumbers() {
        assertEquals("volume 35 percent", LocalRouter.numbers("volume thirty five percent"))
        assertEquals("100", LocalRouter.numbers("one hundred"))
        assertEquals("6 30", LocalRouter.numbers("six thirty"))
    }

    @Test
    fun triesEveryAlternative() {
        assertEquals(OpenApp("youtube"), LocalRouter.match(listOf("you tube call", "youtube kholo")))
    }

    @Test
    fun developerQueriesMatchOnlyRequestedDetail() {
        check(
            LocalCommand.Developer(DeveloperField.Name),
            "who developed this app",
            "developer ka naam kya hai",
            "is app ko kisne banaya",
        )
        check(
            LocalCommand.Developer(DeveloperField.Nickname),
            "developer ka nickname kya hai",
            "what is his nickname",
        )
        check(
            LocalCommand.Developer(DeveloperField.SocialName),
            "developer ka social media name kya hai",
            "what is social media name",
        )
        check(
            LocalCommand.Developer(DeveloperField.InstagramId),
            "developer ka instagram id kya hai",
            "love hacker instagram handle batao",
        )
        check(
            LocalCommand.Developer(DeveloperField.OpenInstagram),
            "follow love hacker on instagram",
            "instagram pe follow karna hai",
            "open developer instagram",
        )
        check(
            LocalCommand.Developer(DeveloperField.SecondInstagramId),
            "developer ka second instagram id batao",
            "lhvisualsofficial instagram id kya hai",
        )
        check(
            LocalCommand.Developer(DeveloperField.OpenSecondInstagram),
            "open developer second instagram",
            "open lhvisualsofficial",
        )
        check(
            LocalCommand.Developer(DeveloperField.Facebook),
            "developer ka facebook link kya hai",
            "developer facebook pe he kya",
        )
        check(
            LocalCommand.Developer(DeveloperField.OpenFacebook),
            "open developer facebook",
            "facebook pe unka profile open karo",
            "developer ka facebook profile kholo",
        )
        check(
            LocalCommand.Developer(DeveloperField.Editing),
            "developer video editing karta hai kya",
            "love hacker lyrics animation",
        )
        check(
            LocalCommand.Developer(DeveloperField.Skills),
            "developer kya karta hai",
            "love hacker bio batao",
        )
        check(
            LocalCommand.OpenDeveloperSocial("youtube"),
            "open developer youtube",
            "developer ka youtube channel kholo",
        )
        check(
            LocalCommand.OpenDeveloperSocial("github"),
            "open developer github profile",
            "developer ko github par follow karo",
        )
        check(
            LocalCommand.OpenDeveloperSocial("x"),
            "open developer twitter profile",
            "love hacker x profile open karo",
        )
        check(
            LocalCommand.OpenDeveloperSocial("threads"),
            "open developer threads",
        )
        check(
            LocalCommand.OpenDeveloperSocial("snapchat"),
            "developer ka snapchat profile dikhao",
        )
        assertEquals(null, LocalRouter.match("follow youtube"))
        check(OpenApp("instagram"), "open instagram", "instagram kholo")
    }

    @Test
    fun mapDirectionsAndCloseMap() {
        check(
            LocalCommand.NavigateMap("mumbai airport", "driving"),
            "navigate to mumbai airport",
            "directions to mumbai airport",
            "mujhe mumbai airport jana hai",
            "mumbai airport ka rasta dikhao",
            "mumbai airport ke liye rasta batao",
            "mumbai airport ki location laga do",
            "location laga do mumbai airport",
            "google map me mumbai airport lagao",
        )
        check(
            LocalCommand.NavigateMap("india gate", "walking"),
            "walk to india gate",
        )
        check(
            LocalCommand.CloseMap,
            "close map",
            "close mini map",
            "map band karo",
            "google map band karo",
            "navigation band karo",
            "hide map",
        )
    }

    @Test
    fun callAndMessageCommands() {
        check(
            LocalCommand.CallControl(accept = true),
            "call uthao",
            "call utha lo",
            "answer call",
            "answer the call",
            "pick up call",
            "call pick karo",
            "phone uthao",
        )
        check(
            LocalCommand.CallControl(accept = false),
            "call cut karo",
            "call kaat do",
            "reject call",
            "decline call",
            "end call",
            "hang up",
            "phone cut karo",
        )
        check(
            LocalCommand.ReadMessage,
            "message padho",
            "read message",
            "read the message",
            "message sunao",
            "kya message aaya hai",
            "kiska message aaya",
            "notification padho",
            "read notification",
            "kya notification aaya hai",
            "kya notification aya",
            "last notification batao",
        )
        check(
            LocalCommand.ReplyMessage("main 5 minute me aa raha hu"),
            "reply karo main 5 minute me aa raha hu",
            "Hey Jarvis, reply karo main 5 minute me aa raha hu",
        )
        check(
            LocalCommand.ReplyMessage("ok coming"),
            "reply ok coming",
        )
        assertNull(LocalRouter.match("call mom"))
        assertNull(LocalRouter.match("open WhatsApp and message Rahul I'm late"))
    }

    @Test
    fun userIdentityQueriesMatchWhoAmI() {
        check(
            LocalCommand.WhoAmI,
            "what is my name",
            "what's my name",
            "who am i",
            "mera naam kya hai",
            "mera name kya hai",
            "main kaun hoon",
            "mujhe pehchante ho",
        )
    }

    @Test
    fun assistantIdentityQueriesAndCustomLead() {
        check(
            LocalCommand.WhoAreYou,
            "what is your name",
            "what's your name",
            "who are you",
            "tumhara naam kya hai",
            "aapka naam kya hai",
            "tum kaun ho",
        )
        assertEquals(OpenApp("youtube"), LocalRouter.match("Hey FRIDAY, YouTube kholo", assistantName = "FRIDAY"))
        assertEquals(OpenApp("youtube"), LocalRouter.match("Maya open youtube", assistantName = "Maya"))
    }
}
