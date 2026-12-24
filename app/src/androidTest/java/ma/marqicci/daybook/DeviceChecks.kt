package ma.marqicci.daybook

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import android.app.NotificationManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.graphics.asAndroidBitmap
import org.junit.*
import org.junit.rules.TestName
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.threeten.bp.*
import org.json.JSONObject
import java.util.Locale
import org.threeten.bp.format.TextStyle

@RunWith(AndroidJUnit4::class)
class DeviceChecks {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()
    @get:Rule val testName=TestName()
    // Run inside the activity rule. A host screencap after instrumentation
    // exits can show the launcher instead of the failing dialog.
    @get:Rule(order=1) val evidence:TestWatcher=object:TestWatcher(){
        override fun failed(e:Throwable, description:Description){
            val registry=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            try {
                val bitmap=checkNotNull(registry.uiAutomation.takeScreenshot())
                try {
                    java.io.File(ctx.cacheDir,"failure-${description.methodName}.png").outputStream().use {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
                    }
                } finally { bitmap.recycle() }
            } catch (capture:Exception) {
                System.err.println("Failure screenshot unavailable: $capture")
                e.addSuppressed(capture)
            }
        }
    }
    val ctx:Context get()=ApplicationProvider.getApplicationContext()
    val sample="An offline premise survives an Android process restart."
    fun openJournal(){ui.waitUntil(10000){ctx.book.ready.value};ui.onNodeWithText("Continue journal",substring=true).performClick()}

    private val requireOffline get()=androidx.test.platform.app.InstrumentationRegistry
        .getArguments().getString("requireOffline")=="true"

    private fun assertOffline(phase:String){
        val network=ctx.getSystemService(ConnectivityManager::class.java)
        Assert.assertNull("OFFLINE_PRECONDITION: unexpected network $phase ${testName.methodName}",network.activeNetwork)
    }

    @Before fun checkStart(){
        if(requireOffline && testName.methodName!="verifyOfflineTransports") assertOffline("before")
        ui.waitUntil(10000){ctx.book.ready.value}
    }

    @After fun checkEnd(){
        if(requireOffline) assertOffline("after")
        Assert.assertEquals("Device persistence error","",ctx.book.error.value)
    }

    @Test fun verifyOfflineTransports(){
        val network=ctx.getSystemService(ConnectivityManager::class.java)
        // A single null sample during modem registration does not establish isolation.
        var offlineSince:Long?=null
        ui.waitUntil(15000){
            val now=SystemClock.elapsedRealtime()
            offlineSince=if(network.activeNetwork==null) offlineSince ?: now else null
            now-(offlineSince ?: now)>=2000L
        }
        assertOffline("after radio setup for")
    }

    @Test fun writeOffline(){
        openJournal()
        ui.onNodeWithText("What I studied").performScrollTo().performTextReplacement(sample)
        ui.waitUntil(10000){ ctx.book.get("draft",today(ctx.book.prefs()).toString(),"study")==sample && ctx.book.saved.value>=ctx.book.queued }
    }
    @Test fun readAfterForceStop(){
        openJournal()
        ui.onNodeWithText(sample).assertExists()
    }
    @Test fun editScheduleAndRetryBell(){
        val b=ctx.book;ui.waitUntil(10000){b.ready.value}
        val now=ZonedDateTime.now(ZoneId.of(b.prefs().getString("zone"))).withSecond(0).withNano(0)
        b.settings {it.getJSONObject("schedule").getJSONObject("weather").put("time","11:47")}
        val a=activities(b).single{it.id=="weather"}
        Assert.assertEquals(LocalTime.of(11,47),a.next(now)!!.toLocalTime())
        b.settings {it.getJSONObject("schedule").getJSONObject("weather").put("enabled",false)}
        Assert.assertFalse(activities(b).any{it.id=="weather"})
        val id=uid();val d=now.toLocalDate().toString()
        b.put("reminder",d,id,JSONObject().put("title","Test reminder").put("time",now.toLocalTime().toString()).put("notify",true).toString());b.flush()
        val event=Intent(ctx,Bell::class.java).setData(Uri.parse("marqicci://alarm/$id")).putExtra("at",now.toInstant().toEpochMilli())
        repeat(2){ctx.sendBroadcast(event)}
        val nm=ctx.getSystemService(NotificationManager::class.java)
        ui.waitUntil(10000){nm.activeNotifications.count { it.tag==id+d }==1}
        Bells.background.submit { }.get()
        Assert.assertEquals(1,b.db.pages().all().count { it.shelf=="delivered" && it.day==d && it.item==id })
        Assert.assertEquals(1,nm.activeNotifications.count { it.tag==id+d })
    }
    @Test fun import28Days(){
        val plan=(1..28).joinToString("\n"){"## Day $it\nInvestigate argument $it.\n"}
        Assert.assertEquals(28,parseCurriculum(plan).size)
        Assert.assertTrue(parseCurriculum(plan).last().contains("argument 28"))
    }

    @Test fun createProjectSessionOffline(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        ui.onNodeWithText("Schedule").performClick()
        ui.onNodeWithText("Add recurring activity").performScrollTo().performClick()
        ui.onNodeWithText("Project",useUnmergedTree=false).performClick()
        ui.onNodeWithText("Activity name").performScrollTo().performTextReplacement("Bench experiment")
        val day=today(b.prefs())
        val skipped=day.plusDays(1).dayOfWeek
        ui.onNodeWithText(skipped.getDisplayName(TextStyle.SHORT,Locale.ENGLISH)).performScrollTo().performClick()
        ui.onNodeWithText("Create activity").performScrollTo().performClick()
        ui.waitUntil(5000){ui.onAllNodesWithTag("nav-0").fetchSemanticsNodes().isNotEmpty()}
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithText("Bench experiment").performScrollTo().performClick()
        ui.onNodeWithText("What I tried").performScrollTo().performTextReplacement("Measured five step responses.")
        val id=activities(b).single{it.title=="Bench experiment"}.id
        Assert.assertFalse(skipped.value in activities(b).single{it.id==id}.weekdays)
        ui.waitUntil(10000){b.get("session",day.toString(),id).contains("five step responses") && b.saved.value>=b.queued}
        val persisted=b.db.pages().all().single { it.shelf=="session" && it.day==day.toString() && it.item==id }
        Assert.assertTrue(ActivitySession.read(persisted.body).answers.contains("Measured five step responses."))
    }

    @Test fun resumeAndCompleteAfterRestart(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs())
        val id=activities(b).single{it.title=="Bench experiment"}.id
        val prior=day.minusDays(1).toString()
        val snapshot=b.get("session",day.toString(),id)
        Assert.assertTrue("Missing saved measurements for "+day+"; sessions="+b.rows("session").map { it.day to ActivitySession.read(it.body).answers },snapshot.contains("five step responses"))
        b.put("session",prior,id,snapshot)
        b.settings { it.getJSONObject("schedule").getJSONObject(id)
            .put("title","New experiment").put("prompts",org.json.JSONArray(listOf("New question"))).put("enabled",false) }
        ui.onNodeWithText("Resume Bench experiment · "+prior).performScrollTo().performClick()
        ui.onNodeWithText("Measured five step responses.").assertExists()
        ui.onNodeWithText(nice(LocalDate.parse(prior),"EEEE, MMMM d, yyyy")+" · "+ActivitySession.read(snapshot).time)
            .assertExists("Expected session for "+prior+". Screen after opening: "+ui.onRoot().printToString())
        ui.onNodeWithText("Mark complete").performScrollTo().assertIsDisplayed().performClick()
        ui.waitForIdle()
        Assert.assertTrue("Expected completed session on "+prior+"; records="+b.rows("session").map { it.day to ActivitySession.read(it.body).complete },
            ActivitySession.read(b.get("session",prior,id)).complete)
        Assert.assertFalse(ActivitySession.read(b.get("session",day.toString(),id)).complete)
        Assert.assertTrue(b.markdown(prior).contains("### What I tried\n\nMeasured five step responses."))
        ui.onNodeWithText("← Agenda").performScrollTo().performClick()
        ui.onNodeWithText("Return to today").performScrollTo().performClick()
        ui.onNodeWithText("Resume Bench experiment · "+prior).assertDoesNotExist()
        ui.onNodeWithText("Bench experiment").performScrollTo().performClick()
        ui.onNodeWithText("What I tried").assertExists()
        ui.onNodeWithText("New question").assertDoesNotExist()
    }

    @Test fun nextWeeklyRunAndLegacyDaily(){
        val zone=ZoneId.of("Africa/Casablanca")
        val after=LocalDate.of(2026,11,27).atTime(10,0).atZone(zone)
        val rule=ActivityTime("lab","Lab",LocalTime.of(9,0),null,true,setOf(1,5))
        Assert.assertEquals(LocalDate.of(2026,11,30),rule.next(after)!!.toLocalDate())
        Assert.assertEquals(LocalDate.of(2026,11,28),rule.copy(weekdays=JSONObject().weekdays()).next(after)!!.toLocalDate())
        val legacy=ActivitySession.fromRule(JSONObject().put("title","Daily").put("time","09:00"))
        Assert.assertEquals(listOf("Notes","Next step"),legacy.prompts)
    }

    private fun capture(name:String,dialog:Boolean=false){
        ui.waitForIdle()
        val surface=if(dialog)ui.onNode(isDialog()) else ui.onRoot()
        surface.assertIsDisplayed()
        val bitmap=if(dialog && android.os.Build.VERSION.SDK_INT<28){
            checkNotNull(androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        } else surface.captureToImage().asAndroidBitmap()
        try {
            java.io.File(ctx.cacheDir,"ui-"+name+".png").outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it))
            }
        } finally { bitmap.recycle() }
    }

    @Test fun captureScreens(){
        ui.waitUntil(10000){ctx.book.ready.value}
        for((index,name) in listOf("today","schedule","brief","journal").withIndex()){
            ui.onNodeWithTag("nav-"+index).performClick()
            ui.onNodeWithText(listOf("Hourly outlook","Recurring items","Lead story","Intellectual journal")[index],
                substring=true,ignoreCase=true).assertExists()
            capture(name)
        }
        ui.onNodeWithText("Focus writing").performClick()
        capture("focus")
    }

    @Test fun forecastPlaybackAndPause(){
        ui.waitUntil(10000){ctx.book.ready.value}
        val trace=ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        trace.performSemanticsAction(SemanticsActions.SetProgress){it(0f)}
        ui.onNodeWithText("Play forecast").performScrollTo()
        ui.mainClock.autoAdvance=false
        try {
            ui.onNodeWithText("Play forecast").performClick()
            ui.mainClock.advanceTimeBy(1700)
            fun hour()=trace.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
            Assert.assertEquals(1f,hour(),0f)
            ui.onNodeWithText("Pause forecast").performClick()
            ui.mainClock.advanceTimeBy(2000)
            Assert.assertEquals(1f,hour(),0f)
        } finally { ui.mainClock.autoAdvance=true }
        capture("forecast")
    }

    @Test fun largerDarkToday(){
        ui.waitUntil(10000){ctx.book.ready.value}
        ui.waitUntil(5000){
            val config=ui.activity.resources.configuration
            (config.uiMode and Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES &&
                kotlin.math.abs(config.fontScale-1.5f)<0.01f
        }
        ui.onNodeWithText("Continue journal").assertIsDisplayed()
        ui.onNodeWithTag("nav-3").assertIsDisplayed()
        capture("dark-large")
    }

    @Test fun focusedJournalUsesDraft(){
        openJournal()
        ui.onNodeWithText("Focus writing").performClick()
        ui.onNodeWithText(sample).assertExists()
        ui.onNodeWithText("How I studied it").assertDoesNotExist()
        ui.onNodeWithText("Next").performClick()
        ui.onNodeWithText("How I studied it").performScrollTo().performTextReplacement("Compared two arguments.")
        ui.waitUntil(10000){ctx.book.get("draft",today(ctx.book.prefs()).toString(),"method")=="Compared two arguments."}
        ui.onNodeWithText("Previous").assertIsDisplayed().performClick()
        ui.onNodeWithText(sample).assertExists()
        ui.onNodeWithText("All sections").performScrollTo().performClick()
        ui.onNodeWithText("Compared two arguments.").assertExists()
        ui.onNodeWithContentDescription("Journal tools").performScrollTo().performClick()
        ui.onNodeWithText("Export Markdown").assertExists()
    }

    @Test fun scheduleAndHourlyDisclosure(){
        ui.waitUntil(10000){ctx.book.ready.value}
        ui.onNodeWithTag("nav-1").performClick()
        ui.onNodeWithText("Notify on device").assertDoesNotExist()
        ui.onNodeWithText("Mohammedia weather").performClick()
        ui.onNodeWithText("Notify on device").assertExists()
        ui.onNodeWithText("Mohammedia weather").performClick()
        ui.onNodeWithText("Notify on device").assertDoesNotExist()
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithText("Mohammedia weather").performScrollTo().performClick()
        ui.onNodeWithText("00:00",substring=true).assertDoesNotExist()
        ui.onNodeWithText("Hourly forecast").performScrollTo().performClick()
        ui.onNodeWithText("00:00",substring=true).assertExists()
    }

    private fun reader()=ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))

    @Test fun headlinesOpenNavigateAndRestore(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val date=today(b.prefs()).toString()
        val stories=b.reports(date).single { it.getString("kind")=="tech" }.getJSONArray("stories")
        val second=stories.getJSONObject(1).getString("title")
        val third=stories.getJSONObject(2).getString("title")
        ui.onNodeWithTag("nav-2").performClick()
        ui.onNodeWithText("Full edition").assertExists()
        ui.onAllNodesWithText("Primary source").assertCountEquals(0)
        ui.onNodeWithContentDescription("Bookmark "+second).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Remove bookmark for "+second).assertExists()
        ui.onNodeWithText(second).performScrollTo().performClick()
        ui.onNodeWithText("2 of 3").assertIsDisplayed()
        ui.onNodeWithText("Bookmarked").assertExists()
        ui.onNodeWithContentDescription("Next story").performClick()
        ui.onNodeWithText(third).assertExists()
        ui.activityRule.scenario.recreate()
        ui.onNodeWithText("3 of 3").assertIsDisplayed()
        ui.onNodeWithContentDescription("Next story").assertIsNotEnabled()
        capture("story-reader")
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.onNodeWithText("Full edition").assertExists()
        ui.onNodeWithContentDescription("Remove bookmark for "+second).performScrollTo().performClick()
        ui.onNodeWithText("Full edition").performScrollTo().performClick()
        ui.onAllNodesWithText("Primary source").assertCountEquals(stories.length())
        ui.activityRule.scenario.recreate()
        ui.onAllNodesWithText("Primary source").assertCountEquals(stories.length())
        ui.onNodeWithText("Headlines").performScrollTo().performClick()
    }

    @Test fun journalJumpsAndResumesByDate(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).toString()
        val sectionKey="journal.lastSection."+day
        val last=b.connection.getString(sectionKey,null)
        val previous=b.rows("draft",day).firstOrNull {it.item=="unresolved"}
        val note="Which assumption needs a new test?"
        try {
            openJournal()
            val count=b.sections().count { b.get("draft",day,it.first).isNotBlank() }
            ui.onNodeWithText("$count of ${b.sections().size} sections written").performScrollTo().performClick()
            ui.onNode(hasAnyAncestor(isDialog()) and hasText("What remains unresolved") and hasClickAction()).performScrollTo().performClick()
            ui.onNodeWithText("Section 4 of 4").assertExists()
            ui.onNodeWithText("What remains unresolved").performScrollTo().performTextReplacement(note)
            ui.waitUntil(5000){b.get("draft",day,"unresolved")==note}
            // The button already clears focus. A separate asynchronous system Back
            // can arrive after the IME closes and leave the journal instead.
            ui.onNodeWithText("All sections").performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.OnClick) { click -> Assert.assertTrue(click()) }
            ui.waitUntil(5000) {
                ui.onAllNodesWithTag("nav-0").fetchSemanticsNodes().isNotEmpty() &&
                    ui.onAllNodesWithText("Focus writing").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithText("Focus writing").performScrollTo().performClick()
            ui.onNodeWithText("Section 4 of 4").assertExists()
            ui.onNodeWithText("Section 4 of 4").performClick()
            capture("section-picker",dialog=true)
            ui.onNode(hasAnyAncestor(isDialog()) and hasText("What I studied") and hasClickAction()).performClick()
            ui.onNodeWithText("Section 1 of 4").assertExists()
            Assert.assertEquals("study",b.connection.getString(sectionKey,null))
            Assert.assertEquals(note,b.get("draft",day,"unresolved"))
        } finally {
            if(previous!=null)b.put(previous.shelf,previous.day,previous.item,previous.body)
            else b.rows("draft",day).firstOrNull { it.item=="unresolved" }?.let(b::remove)
            b.connection.edit().putString(sectionKey,last).commit()
            b.flush()
        }
    }

    private fun assertPersisted(page:Page){
        val b=ctx.book
        ui.waitUntil(5000){b.saved.value>=b.queued || b.error.value.isNotEmpty()}
        Assert.assertEquals("Device persistence error","",b.error.value)
        Assert.assertEquals(page.body,b.get(page.shelf,page.day,page.item))
        Assert.assertEquals(page,b.db.pages().all().single {
            it.shelf==page.shelf && it.day==page.day && it.item==page.item
        })
    }

    @Test fun invalidForecastCacheSurvivesOffline(){
        val b=ctx.book
        val day=today(b.prefs())
        val zone=b.prefs().getString("zone")
        val direct=Page("display","",DisplayOption.Direct.name,"true")
        val row=Page("forecast",day.toString(),zone,"")
        val before=b.rows("display","").filter { it.item==direct.item } +
            b.rows("forecast",row.day).filter { it.item==zone }
        val wrongDay=JSONObject().put("updated",Instant.now().toString()).put("hourly",
            JSONObject("""{"time":["${day.minusDays(1)}T06:00"],"temperature_2m":[37]}"""))
        val offline="Offline. Reconnect to download the forecast."
        try {
            for(body in listOf("{broken",wrongDay.toString())){
                val invalid=row.copy(body=body)
                b.edit(puts=listOf(invalid,direct.copy(body="false")))
                ui.waitUntil(5000){
                    ui.onAllNodesWithText("Illustrative demo forecast").fetchSemanticsNodes().size==1
                }
                ui.onNodeWithText(offline).assertDoesNotExist()
                assertOffline("before enabling direct forecasts in")
                b.edit(puts=listOf(direct))
                // Automatic refresh must run despite the recent timestamp on the wrong day.
                ui.waitUntil(5000){ui.onAllNodesWithText(offline).fetchSemanticsNodes().size==1}
                ui.onNodeWithText(offline).performScrollTo().assertIsDisplayed()
                ui.onNodeWithText("Illustrative demo forecast").assertDoesNotExist()
                ui.onNodeWithText("37°C").assertDoesNotExist()
                ui.onNodeWithText("Offline. Showing the saved forecast.").assertDoesNotExist()
                assertPersisted(invalid)
            }
        } finally { b.edit(puts=before,removals=listOf(row,direct));b.flush() }
    }

    @Test fun customizeAndReadCachedForecast(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs())
        val zone=b.prefs().getString("zone")
        val hourly=JSONObject("""{"time":["${day}T06:00","${day}T07:00","${day}T08:00"],"temperature_2m":[8,12,13],"precipitation_probability":[0,42,null]}""")
        val cache=Page("forecast",day.toString(),zone,JSONObject().put("hourly",hourly).put("updated",Instant.now().toString()).toString())
        val previous=b.rows("display")+b.rows("forecast",day.toString()).filter { it.item==zone }
        try {
            b.edit(puts=listOf(cache))
            ui.onNodeWithContentDescription("Customize Today").performClick()
            ui.onNodeWithText("Hourly forecast on Today").performScrollTo().performClick()
            ui.onNodeWithText("Done").performClick()
            ui.onNodeWithText("Hourly outlook").assertDoesNotExist()
            ui.activityRule.scenario.recreate()
            ui.onNodeWithText("Hourly outlook").assertDoesNotExist()
            ui.onNodeWithContentDescription("Customize Today").performClick()
            ui.onNodeWithText("Hourly forecast on Today").performScrollTo().performClick()
            ui.onNodeWithText("Animate charts").performScrollTo().performClick()
            ui.onNodeWithText("Connect to Open-Meteo").performScrollTo().performClick()
            ui.onNodeWithText("Done").performClick()
            ui.onNodeWithText("Play forecast").assertDoesNotExist()
            val trace=ui.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
            trace.performSemanticsAction(SemanticsActions.SetProgress){it(2f)}
            ui.onNodeWithText("Rain unavailable").assertExists()
            Assert.assertTrue(trace.fetchSemanticsNode().config[SemanticsProperties.StateDescription].contains("Rain unavailable"))
            trace.performSemanticsAction(SemanticsActions.SetProgress){it(0f)}
            ui.onNodeWithText("Rain 0%").assertExists()
            Assert.assertTrue(trace.fetchSemanticsNode().config[SemanticsProperties.StateDescription].contains("Rain 0%"))
            ui.onNodeWithContentDescription("Next hour").performScrollTo().performClick()
            ui.onNodeWithContentDescription("Previous hour").performScrollTo().performClick()
            ui.onNodeWithText("8°C").assertExists()
            ui.onNodeWithContentDescription("Next hour").performScrollTo().performClick()
            ui.onNodeWithText("12°C").assertExists()
            ui.onNodeWithText("Rain 42%").assertExists()
            assertOffline("before refreshing the cache in")
            ui.onNodeWithText("Offline. Showing the saved forecast.").assertDoesNotExist()
            ui.onNodeWithContentDescription("Refresh forecast").performScrollTo().assertIsDisplayed().performClick()
            ui.waitUntil(5000){
                ui.onAllNodesWithText("Offline. Showing the saved forecast.").fetchSemanticsNodes().size==1
            }
            ui.onNodeWithText("Offline. Showing the saved forecast.").assertExists()
            ui.onNodeWithText("12°C").assertExists()
            Assert.assertEquals(cache.body,b.get("forecast",day.toString(),zone))
            assertPersisted(cache)
        } finally { b.edit(puts=previous,removals=b.rows("display")+cache);b.flush() }
    }

    @Test fun forecastInputCoverage(){
        val day=LocalDate.parse("2026-12-10")
        val data=JSONObject("""{"time":["bad","${day}T06:00","${day}T07:00","2026-12-11T09:00"],"temperature_2m":[8,null,-2,20],"precipitation_probability":[15,0,188,40]}""")
        val hours=forecastHours(data,day)
        Assert.assertEquals(listOf(null,-2.0),hours.map { it.celsius })
        Assert.assertEquals(listOf(0,null),hours.map { it.rain })
        val query=Uri.parse(OpenMeteo.url(day,"Africa/Casablanca").toString())
        Assert.assertEquals("api.open-meteo.com",query.host)
        Assert.assertEquals("Africa/Casablanca",query.getQueryParameter("timezone"))
        Assert.assertEquals(day.toString(),query.getQueryParameter("start_date"))
        Assert.assertEquals(day.toString(),query.getQueryParameter("end_date"))
        val demo=org.json.JSONArray(ctx.assets.open("demo.json").bufferedReader().use { it.readText() }).getJSONObject(0)
        val current=ZoneId.of("Europe/Paris")
        val published=JSONObject().put("zone","Africa/Casablanca")
        Assert.assertEquals("Africa/Casablanca",forecastZone(published,current).id)
        Assert.assertEquals(current,forecastZone(JSONObject(),current))
        Assert.assertEquals(current,forecastZone(published.put("demo",true),current))
        Assert.assertEquals(24,reportedHours(demo,day).size)
        Assert.assertEquals(8.0,reportedHours(demo,day).first().celsius!!,0.01)
    }

    @Test fun thresholdJumpsAndLegacyDaylight(){
        ui.waitUntil(10000){ctx.book.ready.value}
        val date=today(ctx.book.prefs())
        val demo=org.json.JSONArray(ctx.assets.open("demo.json").bufferedReader().use { it.readText() }).getJSONObject(0)
        val hours=reportedHours(demo,date)
        Assert.assertEquals(false,hours.first().daylight)
        Assert.assertEquals(true,hours[12].daylight)
        Assert.assertEquals(listOf(9,18),forecastCues(hours).map { it.index })
        val data=JSONObject("""{"time":["${date}T01:00","${date}T03:00"],"wind_gusts_10m":[-2,35],"uv_index":[null,3],"is_day":[2,0]}""")
        val parsed=forecastHours(data,date)
        Assert.assertNull(parsed.first().daylight)
        Assert.assertFalse(parsed.first().hasReading)
        Assert.assertEquals(listOf(1,1),forecastCues(parsed).map { it.index })
        ui.onNodeWithContentDescription("Jump to Rain ≥50% at 18:00").performScrollTo().performClick()
        ui.onNodeWithText("Rain 55%").assertExists()
        ui.onNodeWithText("Daylight · 18:00",ignoreCase=true).assertExists()
        ui.onNodeWithText("Hourly outlook").performScrollTo()
        capture("rain")
    }

    private fun enterResearchQuery(query:String){
        val input=hasAnyAncestor(isDialog()) and hasText("Topic or author") and hasSetTextAction()
        val field=ui.onNode(input)
        // Text replacement and the IME action are separate operations. Confirm
        // the dialog has consumed the edit before asking it to finish typing.
        field.performTextReplacement(query)
        ui.waitUntil(5000){ui.onAllNodes(input and hasText(query)).fetchSemanticsNodes().size==1}
        field.performImeAction()
        ui.waitUntil(5000){ui.onAllNodes(input and isFocused()).fetchSemanticsNodes().isEmpty()}
        field.assertIsNotFocused()
    }

    private fun assertSavedResult(day:String,ref:JSONObject){
        val title=hasAnyAncestor(isDialog()) and hasText(ref.getString("title"))
        val saved=hasAnyAncestor(isDialog()) and hasText("In entry")
        ui.waitUntil(5000){ui.onAllNodes(saved).fetchSemanticsNodes().size==1}
        ui.onAllNodes(title).assertCountEquals(1)
        ui.onNode(saved).performScrollTo().assertIsDisplayed().assertIsNotEnabled()
        val row=ctx.book.rows("reference",day).single { it.item==referenceKey(ref) }
        Assert.assertEquals(ref.getString("url"),JSONObject(row.body).getString("url"))
        assertPersisted(row)
    }

    @Test fun notebookHistoryAndSavedResearch(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val date=today(b.prefs())
        val other=if(date.dayOfWeek.value==1)date.plusDays(1) else date.minusDays(1)
        val item=JSONObject("""{"title":"Motor feedback","by":"A. Lee","year":"2025","source":"Crossref","doi":"10.1234/demo","kind":"journal article","url":"https://doi.org/10.1234/demo","retrieved":"2026-12-01T00:00:00Z"}""")
        val id=referenceKey(item)
        val rows=listOf(Page("reference",other.toString(),id,item.toString()),Page("draft",other.toString(),"study","Measure motor torque"))
        val before=b.state.value.filter { it.day==other.toString() && it.shelf in listOf("reference","draft") }
        try {
            b.edit(rows)
            val week=writingWeek(b.state.value,date)
            Assert.assertEquals(3,week.single {it.day==other}.count)
            Assert.assertEquals(1,readingMatches(b.state.value,"feedback Lee").size)
            Assert.assertTrue(readingMatches(b.state.value,"feedback Lee",setOf(id)).isEmpty())
            val status=JSONObject().put("source","Crossref").put("count",0)
            Assert.assertEquals("Crossref · busy",registrySummary(status.put("status","busy")))
            Assert.assertEquals("Crossref · live · 0 found",registrySummary(status.put("status","live")))
            Assert.assertEquals(1,weekDates(date).first().dayOfWeek.value)
            openJournal()
            ui.onNodeWithText("Research").performScrollTo().performClick()
            enterResearchQuery("motor")
            ui.waitForIdle()
            ui.onNode(hasAnyAncestor(isDialog()) and hasText("Add to entry")).performScrollTo().assertIsDisplayed().performClick()
            ui.waitUntil(5000) { b.get("reference",date.toString(),id).isNotBlank() && b.saved.value>=b.queued }
            ui.onNodeWithText("In entry").assertExists().assertIsNotEnabled()
            assertSavedResult(date.toString(),item)
            capture("reference",dialog=true)
            ui.onNodeWithText("Close").performClick()
            ui.onNodeWithText("Reading list").performScrollTo()
            Assert.assertTrue(b.markdown(date.toString()).contains("https://doi.org/10.1234/demo"))
            ui.onNodeWithContentDescription(nice(other,"EEEE, MMMM d")+", 3 words, 1 reference, 0 questions")
                .performScrollTo().performClick()
            ui.onNodeWithText("Measure motor torque").assertExists()
            // The bottom navigation is intentionally hidden while an IME is visible.
            ui.waitUntil(5000){ui.onAllNodesWithTag("nav-0").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithTag("nav-0").performClick()
            ui.onNodeWithTag("nav-3").performClick()
            ui.onNodeWithText("Measure motor torque").assertExists()
            ui.onNodeWithText("Research").performScrollTo()
            capture("week")
        } finally {
            b.edit(before,rows+b.rows("reference",date.toString()).filter {it.item==id})
            b.flush()
        }
    }

    @Test fun stepBetweenAgendaItems(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val date=today(b.prefs()).toString()
        val items=listOf("01:01" to "First lab", "01:02" to "Second lab").map { (clock,title)->
            Page("reminder",date,"qa-"+clock,JSONObject().put("time",clock).put("title",title).toString())
        }
        b.edit(puts=items)
        try {
            val previous=ui.onNodeWithContentDescription("Previous agenda item")
            repeat(10){
                if(!previous.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)) previous.performClick()
            }
            ui.onNodeWithText("01:01 · First lab").assertExists()
            ui.onNodeWithContentDescription("Next agenda item").performClick()
            ui.onNodeWithText("01:02 · Second lab").performClick()
            ui.onNodeWithText("Second lab").assertExists()
            ui.onNodeWithText("Agenda").performClick()
            ui.onNodeWithText("01:02 · Second lab").assertExists()
        } finally { b.edit(removals=items);b.flush() }
    }

    private fun assertReadingPosition(key:String, expected:Double){
        val action=ui.onNodeWithText("Save to journal")
        ui.waitForIdle()
        try {
            ui.waitUntil(8000){
                runCatching {
                    val axis=reader().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
                    action.assertIsDisplayed()
                    kotlin.math.abs(axis.value()/axis.maxValue()-expected)<0.025
                }.getOrDefault(false)
            }
        } catch(failure:Throwable){
            val axis=runCatching {reader().fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]}.getOrNull()
            throw AssertionError("Saved offset="+ctx.book.connection.getInt(key,0)+" saved range="+ctx.book.connection.getInt(key+".range",0)+
                " expected fraction="+expected+" actual offset="+axis?.value?.invoke()+" actual range="+axis?.maxValue?.invoke()+
                ". "+ui.onRoot().printToString(),failure)
        }
    }

    @Test fun resumeEditionAfterRestart(){
        ui.waitUntil(10000){ctx.book.ready.value}
        val d=today(ctx.book.prefs()).toString()
        ui.onNodeWithTag("nav-2").performClick()
        ui.onNodeWithText("Robotics").performScrollTo().performClick()
        ui.onNodeWithText("Save to journal").performScrollTo()
        reader().performSemanticsAction(SemanticsActions.ScrollBy){it(0f,10000f)}
        ui.onNodeWithText("Save to journal").assertIsDisplayed()
        val key="brief.position."+d+".Robotics"
        ui.waitUntil(10000){ctx.book.connection.getInt(key,0)>0 && ctx.book.connection.getInt(key,0)==ctx.book.connection.getInt(key+".range",-1)}
        val position=1.0
        ui.activityRule.scenario.recreate()
        assertReadingPosition(key,position)
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithTag("nav-2").performClick()
        assertReadingPosition(key,position)
    }

    @Test fun reopenBriefAfterProcessStop(){
        ui.waitUntil(10000){ctx.book.ready.value}
        val key="brief.position."+today(ctx.book.prefs())+".Robotics"
        val position=ctx.book.connection.getInt(key,0).toDouble()/ctx.book.connection.getInt(key+".range",1)
        Assert.assertEquals(1.0,position,0.025)
        ui.onNodeWithTag("nav-2").performClick()
        assertReadingPosition(key,position)
        if(ui.onAllNodesWithText("Edition start").fetchSemanticsNodes().isNotEmpty()){
            ui.onNodeWithText("Edition start").performClick()
        }
        ui.onNode(isSelectable() and hasText("Robotics")).performScrollTo().assertIsSelected()
    }

    @Test fun archiveFindsEssayOnlyDate(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).minusDays(13)
        val text="Constraint from the second experiment"
        b.put("essay","","archive-qa",JSONObject().put("title","Workshop notebook").put("body",text)
            .put("days",org.json.JSONArray(listOf(day.toString()))).toString())
        openJournal()
        ui.onNodeWithContentDescription("Find an entry").performClick()
        ui.onNodeWithText("Search entries, tags and notes").performTextReplacement(text)
        ui.onNode(hasText(day.toString(),substring=true) and hasClickAction()).performClick()
        ui.onNodeWithText(nice(day,"MMM d, yyyy")).assertExists()
        Assert.assertTrue(b.markdown(day.toString()).contains(text))
    }

    @Test fun passageExportRetainsReadingAndQuotedLines(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).minusDays(3).toString()
        val quote="Premise one\nPremise two"
        val source="https://plato.stanford.edu/entries/tarski-truth/"
        val note=JSONObject().put("quote",quote).put("kind","Find a follow-up reading")
            .put("snapshot",quote).put("section","study").put("response","Check the definition.").put("url",source)
        b.put("draft",day,"study",quote+"\nMy conclusion.")
        b.put("feedback",day,"qa-passage",note.toString())
        val md=b.markdown(day)
        Assert.assertTrue("Missing reading URL",md.contains(source))
        Assert.assertTrue("Every selected line should be quoted",md.contains("> Premise one\n> Premise two"))
        Assert.assertEquals(quote+"\nMy conclusion.",b.get("draft",day,"study"))
    }

    @Test fun datedBookmarksAndBeachObservations(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).toString()
        val story=b.reports(day).single { it.getString("kind")=="tech" }.arr("stories").objects().first {it.getString("topic")=="Robotics"}
        val id=identity(story.getString("url"))
        ui.onNodeWithTag("nav-2").performClick()
        // The topic selector also has a button in the pinned reading controls.
        if(ui.onAllNodesWithText("Edition start").fetchSemanticsNodes().isNotEmpty())ui.onNodeWithText("Edition start").performClick()
        ui.onNode(isSelectable() and hasText("Robotics")).performScrollTo().performClick()
        ui.onNodeWithText("Bookmark").performScrollTo().performClick()
        ui.onNodeWithText("Save to journal").performScrollTo().performClick()
        Assert.assertEquals(story.getString("title")+"\n"+story.getString("url"),b.get("note",day,id))
        Assert.assertEquals(1,b.rows("bookmark").count {it.item==id})
        ui.onNodeWithTag("nav-0").performClick()
        ui.onNodeWithText("Mannesmann swim check").performScrollTo().performClick()
        ui.onNodeWithText("Waves, gap flow, flags and exit").performScrollTo().performTextReplacement("Observed posted flag at the exit.")
        ui.onNodeWithText("Save observation").performScrollTo().performClick()
        ui.waitUntil(10000){b.rows("observation",day).any { it.body.contains("Observed posted flag") }}
        Assert.assertTrue(b.markdown(day).contains("Observed posted flag"))
    }

    @Test fun malformedEventDeadlineCannotCreateAnAlarm(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).toString()
        val e=JSONObject().put("title","Test event").put("url","https://example.org/fixture-event")
            .put("mode","Remote").put("eligibility","Reviewed test entry").put("deadline","2026-02-30").put("time","25:68")
        val report=JSONObject().put("kind","hacks").put("title","Hackathon digest").put("summary","One fixture")
            .put("events",org.json.JSONArray().put(e))
        val row=Page("report",day,"hacks",report.toString())
        b.edit(listOf(row))
        try {
            ui.onNodeWithText("Hackathon digest").performScrollTo().performClick()
            ui.onNodeWithText("Application deadline unverified").assertExists()
            ui.onNodeWithText("Add deadline to Schedule").assertDoesNotExist()
        } finally { b.remove(row);b.flush() }
    }

    @Test fun rapidOfflineEditsStayOnTheirDate(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val first=today(b.prefs()).minusDays(20).toString()
        val second=today(b.prefs()).minusDays(19).toString()
        repeat(120){n->
            b.put("draft",first,"study","Argument A "+n)
            b.put("draft",second,"study","Argument B "+n)
        }
        b.flush()
        val persisted=b.db.pages().all().filter { it.shelf=="draft" && it.item=="study" }
        Assert.assertEquals("Argument A 119",persisted.single{it.day==first}.body)
        Assert.assertEquals("Argument B 119",persisted.single{it.day==second}.body)
    }

    @Test fun realServerRecoversPendingChanges(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val args=androidx.test.platform.app.InstrumentationRegistry.getArguments()
        val token=requireNotNull(args.getString("apiToken"))
        val day=today(b.prefs()).toString()
        b.settings { p->
            val sources=p.getJSONObject("sources")
            sources.namesList().forEach { sources.put(it,false) }
            p.getJSONObject("schedule").getJSONObject("tech").put("time","08:17")
        }
        b.connection.edit().putString("url","http://127.0.0.1:18731").putString("key","wrong-credential").commit()
        try {
            val rejected=runCatching { Api.sync(b,day) }.exceptionOrNull()
            Assert.assertTrue("Expected an explicit authentication failure: "+rejected,rejected?.message?.contains("401")==true)
            Assert.assertTrue(b.get("meta","","pending").isNotEmpty())
            b.connection.edit().putString("key",token).commit()
            val status=Api.status(b)
            Assert.assertTrue(status.arr("registries").texts().containsAll(listOf("Crossref","DataCite")))
            Assert.assertEquals(4,status.arr("reports").length())
            val research=Api.research(b,"motor study","auto")
            Assert.assertTrue(research.getBoolean("fallback"))
            Assert.assertEquals(2,research.arr("steps").length())
            val source=research.arr("results").objects().single()
            Assert.assertEquals("DataCite",source.getString("source"))
            Assert.assertEquals("https://doi.org/10.1234/test-fixture",source.getString("url"))
            Api.sync(b,day,"tech")
            Api.sync(b,day,"tech")
            Assert.assertEquals("",b.get("meta","","pending"))
            Assert.assertEquals(1,b.rows("report",day).count { it.item=="tech" })
            val report=b.reports(day).single { it.getString("kind")=="tech" }
            Assert.assertFalse(report.getBoolean("demo"))
            Assert.assertEquals("08:17",report.getString("time"))
            Assert.assertEquals(day,report.getString("day"))
            openJournal()
            ui.onNodeWithText("Research").performScrollTo().performClick()
            enterResearchQuery("motor study")
            ui.onNodeWithText("Search online").performScrollTo().performClick()
            ui.waitUntil(10000){ui.onAllNodesWithText("Edit search").fetchSemanticsNodes().isNotEmpty()}
            ui.onNodeWithText("Tried a second registry.").assertExists()
            ui.onNode(hasAnyAncestor(isDialog()) and hasText("Add to entry")).performScrollTo().assertIsDisplayed().performClick()
            val id=referenceKey(source)
            ui.waitUntil(5000){b.get("reference",day,id).isNotBlank() && b.saved.value>=b.queued}
            ui.onAllNodes(hasAnyAncestor(isDialog()) and hasText("Motor study fixture")).assertCountEquals(1)
            ui.onNodeWithText("In entry").assertIsNotEnabled()
            assertSavedResult(day,source)
            capture("lookup",dialog=true)
            ui.onNodeWithText("Edit search").performScrollTo().performClick()
            ui.onNodeWithText("motor study").assertExists()
            ui.onNodeWithText("Close").performClick()
            b.connection.edit().remove("url").remove("key").commit()
            Assert.assertTrue(b.markdown(day).contains(source.getString("url")))
            Assert.assertTrue(JSONObject(b.get("reference",day,id)).getString("retrieved").isNotBlank())
            Assert.assertTrue(b.reports(day).any { it.getString("kind")=="tech" && !it.getBoolean("demo") })
        } finally { b.connection.edit().remove("url").remove("key").commit() }
    }

    @Test fun deadlineConversionHandlesMidnightAndPartialDates(){
        val zone=ZoneId.of("Africa/Casablanca")
        val event=JSONObject().put("deadlineAt","2026-11-26T23:30:00Z")
        val deadline=requireNotNull(eventDeadline(event,zone))
        Assert.assertEquals(LocalDate.of(2026,11,26),deadline.day)
        Assert.assertEquals(LocalTime.of(23,30),deadline.time)
        val before=eventDeadline(JSONObject().put("deadlineAt","2026-09-19T23:30:00Z"),zone)
        val after=eventDeadline(JSONObject().put("deadlineAt","2026-09-20T23:30:00Z"),zone)
        Assert.assertEquals(EventDeadline(LocalDate.of(2026,9,20),LocalTime.of(0,30)),before)
        Assert.assertEquals(EventDeadline(LocalDate.of(2026,9,20),LocalTime.of(23,30)),after)
        val winter=eventDeadline(JSONObject().put("deadlineAt","2026-02-26T23:30:00Z"),zone)
        Assert.assertEquals(EventDeadline(LocalDate.of(2026,2,26),LocalTime.of(23,30)),winter)
        Assert.assertNull(eventDeadline(event.put("deadlineAt","unconfirmed"),zone))
        event.remove("deadlineAt")
        event.put("deadline","2026-11-27")
        Assert.assertNull(requireNotNull(eventDeadline(event,zone)).time)
        Assert.assertNull(eventDeadline(event.put("deadline","2026-02-30"),zone))
    }

    @Test fun badLegacyReminderLeavesAgendaAndOtherAlarmsAvailable(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val day=today(b.prefs()).toString()
        val old=Page("reminder",day,"qa-bad-time",JSONObject().put("title","Old reminder").put("time","25:68").toString())
        val valid=Page("reminder",day,"qa-good-time",JSONObject().put("title","Valid reminder").put("time","21:30").toString())
        b.edit(listOf(old,valid))
        try {
            ui.onNodeWithText("Old reminder").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Personal reminder · time unverified").assertExists()
            val ids=activities(b).map { it.id }
            Assert.assertTrue(valid.item in ids)
            Assert.assertFalse(old.item in ids)
        } finally {b.edit(removals=listOf(old,valid));b.flush()}
    }

    @Test fun pausingFromScheduleUpdatesToday(){
        val b=ctx.book
        ui.waitUntil(10000){b.ready.value}
        val original=b.prefs().getJSONObject("schedule").getJSONObject("swim").getBoolean("enabled")
        try {
            ui.onNodeWithTag("nav-1").performClick()
            ui.onNodeWithText("Mannesmann swim check").performScrollTo().performClick()
            ui.onNodeWithText("Enabled").performScrollTo().performClick()
            ui.waitUntil(5000){b.prefs().getJSONObject("schedule").getJSONObject("swim").getBoolean("enabled")!=original}
            ui.onNodeWithTag("nav-0").performClick()
            if(original)ui.onNodeWithText("Mannesmann swim check").assertDoesNotExist()
            else ui.onNodeWithText("Mannesmann swim check").assertExists()
        } finally {
            b.settings { it.getJSONObject("schedule").getJSONObject("swim").put("enabled",original) };b.flush()
        }
    }
}

