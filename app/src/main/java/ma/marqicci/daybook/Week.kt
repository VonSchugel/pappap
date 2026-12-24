package ma.marqicci.daybook

import android.animation.ValueAnimator
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import org.threeten.bp.LocalDate

private val words=Regex("""\S+""")
private fun Int.label(noun: String) = "$this $noun" + if(this==1) "" else "s"
data class WeekDay(val day: LocalDate, val count: Int, val references: Int=0, val questions: Int=0)

fun weekDates(date: LocalDate): List<LocalDate> {
    val start=date.minusDays(date.dayOfWeek.value-1L)
    return List(7) { start.plusDays(it.toLong()) }
}

fun writingWeek(pages: List<Page>, date: LocalDate): List<WeekDay> {
    val dates=weekDates(date)
    val first=dates.first().toString()
    val last=dates.last().toString()
    val rows=pages.filter { it.day in first..last }.groupBy { it.day }
    return dates.map { day ->
        val entry=rows[day.toString()].orEmpty()
        WeekDay(day,entry.filter { it.shelf=="draft" }.sumOf { words.findAll(it.body).count() },
            entry.count { it.shelf=="reference" },entry.count { it.shelf=="question" })
    }
}

fun agendaWeek(items: Collection<ActivityTime>, date: LocalDate) = weekDates(date).map { day ->
    WeekDay(day,items.count { if(it.date!=null) it.date==day else day.dayOfWeek.value in it.weekdays })
}

@Composable private fun WeekBars(days: List<WeekDay>, selected: LocalDate, writing: Boolean, onDay: (LocalDate)->Unit) {
    val peak=days.maxOf { it.count }.coerceAtLeast(1)
    val motion=DisplayOption.Motion.enabled() && ValueAnimator.areAnimatorsEnabled()
    val track=if(writing) Color(0xff42665d) else line
    val fill=if(writing) Color(0xff88cebb) else leaf
    val active=if(writing) Color(0xffffd58c) else MaterialTheme.colorScheme.tertiary
    val type=if(writing) Color(0xffe2f1e9) else ink
    val hasResearch=writing && days.any { it.references>0 || it.questions>0 }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
        days.forEach { data ->
            val current=selected==data.day
            val label=nice(data.day,"EEEE, MMMM d") + if(writing)
                ", ${data.count.label("word")}, ${data.references.label("reference")}, ${data.questions.label("question")}"
                else ", ${data.count} scheduled"
            val target=data.count.toFloat()/peak
            val ratio by animateFloatAsState(target,if(motion)tween(320) else snap(),label="Daily total")
            Column(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                .background(if(current)active.copy(alpha=.16f) else Color.Transparent)
                .clickable(role=Role.Button,onClickLabel=if(writing)"Open entry" else "View schedule"){onDay(data.day)}
                .semantics { contentDescription=label; this.selected=current }
                .padding(vertical=5.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                Text(nice(data.day,"EEE").take(1),color=if(current) active else type,fontSize=11.sp)
                Canvas(Modifier.fillMaxWidth().height(29.dp).padding(vertical=3.dp)) {
                    val width=minOf(size.width*.56f,18.dp.toPx())
                    val x=(size.width-width)/2
                    val baseline=2.dp.toPx()
                    val height=baseline+(size.height-baseline)*ratio
                    drawRoundRect(if(data.count==0)track else if(current)active else fill,
                        Offset(x,size.height-height), Size(width,height),CornerRadius(3.dp.toPx()))
                }
                Text(data.day.dayOfMonth.toString(),fontFamily=FontFamily.Monospace,
                    color=if(current) active else type,fontSize=12.sp)
                if (hasResearch) {
                    Row(Modifier.height(16.dp),verticalAlignment=Alignment.CenterVertically,
                        horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                        val tint=if(current) active else fill
                        if(data.references>0) Mark(R.drawable.ic_research,Modifier.size(13.dp),tint)
                        if(data.questions>0) Text("?",color=tint,fontSize=11.sp,lineHeight=13.sp)
                    }
                }
            }
        }
    }
}

@Composable fun NotebookWeek(date: LocalDate, open: (LocalDate)->Unit, research: ()->Unit) {
    val pages=LocalPages.current
    val days=remember(pages,date) { writingWeek(pages,date) }
    val data=days.first { it.day==date }
    val ivory=Color(0xfffff6df)
    val mint=Color(0xffb6ddcf)
    Surface(shape=RoundedCornerShape(18.dp),color=Color(0xff153f39)) {
        Column(Modifier.fillMaxWidth().padding(horizontal=13.dp,vertical=10.dp),
            verticalArrangement=Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Eyebrow("Draft words",mint)
                    Text(data.count.toString(),fontFamily=FontFamily.Serif,color=ivory,fontSize=27.sp,lineHeight=31.sp)
                }
                TextButton(onClick=research,colors=ButtonDefaults.textButtonColors(contentColor=ivory)) {
                    Mark(R.drawable.ic_research,Modifier.size(19.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Research")
                }
            }
            WeekBars(days,date,true,open)
            Text("${days.sumOf { it.count }.label("word")} this week",
                color=mint,fontSize=12.sp,lineHeight=17.sp)
            if (days.any { it.references>0 || it.questions>0 }) Text(
                nice(date,"MMM d")+" · ${data.references.label("saved source")} · ${data.questions.label("question")}",
                color=mint,fontSize=12.sp,lineHeight=17.sp)
        }
    }
}

@Composable fun ScheduleWeek(items: Collection<ActivityTime>, date: LocalDate) {
    val days=agendaWeek(items,date)
    var choice by rememberSaveable(date.toString()) { mutableStateOf<String?>(null) }
    val current=days.firstOrNull { it.day.toString()==choice }?.day ?: date
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(4.dp)) {
        WeekBars(days,current,false) { choice=if(it.toString()==choice)null else it.toString() }
        val count=days.first { it.day==current }.count
        Caption(nice(current,"EEE, MMM d")+" · $count scheduled · ${days.sumOf { it.count }} this week")
        if(choice!=null) {
            items.filter { if(it.date!=null) it.date==current else current.dayOfWeek.value in it.weekdays }
                .sortedBy { it.clock }.forEach { Text(it.clock.toString()+"   "+it.title,color=ink,fontSize=14.sp) }
            Action("Close day"){choice=null}
        }
    }
}
