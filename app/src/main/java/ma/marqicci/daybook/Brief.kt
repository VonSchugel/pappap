package ma.marqicci.daybook

import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.threeten.bp.LocalDate

@Composable private fun rememberBriefScroll(b:Book,positionKey:String,hasContent:Boolean):ScrollState {
    val initialOffset=remember(positionKey){b.connection.getInt(positionKey,0)}
    val initialRange=remember(positionKey){b.connection.getInt(positionKey+".range",0)}
    val scroll=remember(positionKey){ScrollState(initialOffset)}
    var restored by remember(positionKey){mutableStateOf(false)}
    fun savePosition(){
        if(restored && scroll.maxValue in 1 until Int.MAX_VALUE){
            b.connection.edit().putInt(positionKey,scroll.value).putInt(positionKey+".range",scroll.maxValue).apply()
        }
    }
    if(hasContent){
        LaunchedEffect(scroll,positionKey){
            if(initialOffset>0){
                snapshotFlow { scroll.maxValue }.first { it<Int.MAX_VALUE }
                repeat(3){withFrameNanos { }}
                val target=if(initialRange>0) Math.round(scroll.maxValue * (initialOffset.toDouble()/initialRange)).toInt()
                    else initialOffset
                scroll.scrollTo(target.coerceIn(0,scroll.maxValue))
            }
            restored=true
            snapshotFlow { if(!scroll.isScrollInProgress) scroll.value to scroll.maxValue else null }
                .filterNotNull().distinctUntilChanged().collect { savePosition() }
        }
        DisposableEffect(scroll,positionKey){ onDispose { savePosition() } }
    }
    return scroll
}

@Composable fun Brief(b:Book,d:LocalDate,refresh:()->Unit){
    LocalPages.current
    val edition=b.reports(d.toString()).firstOrNull { it.optString("kind")=="tech" }
    val options=listOf("All","AI models","Developer tools","Robotics","Saved")
    val filterKey="brief.filter."+d
    var filter by remember(d){
        mutableStateOf(b.connection.getString(filterKey,"All")?.takeIf { it in options } ?: "All")
    }
    fun selectTopic(topic:String){
        b.connection.edit().putString(filterKey,topic).apply()
        filter=topic
    }
    val scope=rememberCoroutineScope()
    var prefs by remember {mutableStateOf(false)}
    val stories=if(filter=="Saved") b.rows("bookmark").map { JSONObject(it.body) } else edition?.arr("stories")?.objects().orEmpty()
    val visible=stories.filter { filter in listOf("All","Saved") || it.optString("topic")==filter }
    var layout by remember { mutableStateOf(b.connection.getString("brief.layout",null)) }
    key(d,filter){
        val fullKey="brief.position."+d+"."+filter
        val previousReading=remember(fullKey){b.connection.getInt(fullKey,0)>0}
        val headlines=visible.size>1 && (layout?.let { it=="headlines" } ?: !previousReading)
        val readerKey="brief.reader."+d+"."+filter
        var selectedUrl by remember { mutableStateOf(b.connection.getString(readerKey,null)) }
        fun read(url:String?){
            selectedUrl=url
            b.connection.edit().putString(readerKey,url).apply()
        }
        val index=visible.indexOfFirst { it.optString("url")==selectedUrl }
        if(selectedUrl!=null && index<0 && (edition!=null || filter=="Saved")){
            LaunchedEffect(selectedUrl){ read(null) }
        }
        if(headlines && index>=0){
            BackHandler { read(null) }
            val editionLabel=when {
                filter=="Saved" -> "Saved"
                edition?.optBoolean("demo")==true -> "Demo edition"
                else -> nice(d,"MMM d")
            }
            StoryReader(b,d,visible,index,fullKey,editionLabel,::read)
        }else{
            val scroll=rememberBriefScroll(b,if(headlines)fullKey+".headlines" else fullKey,visible.isNotEmpty())
            val threshold=with(LocalDensity.current){200.dp.roundToPx()}
            val reading by remember(scroll,threshold){derivedStateOf { scroll.value>threshold }}
            var choosingTopic by remember {mutableStateOf(false)}
            Box(Modifier.fillMaxSize()){
                Screen(scroll=scroll){
                    Column {
                        Eyebrow(nice(d,"EEEE · MMMM d"))
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.weight(1f)){PageTitle("Tech Brief")}
                            IconAction(R.drawable.ic_sliders,"Edition preferences"){prefs=true}
                            if(d==today(b.prefs()))IconAction(R.drawable.ic_refresh,"Refresh edition",refresh)
                        }
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Box(Modifier.weight(1f)){
                                if(edition!=null || filter=="Saved") Caption(
                                    (if(filter=="Saved")"Saved · " else if(edition?.optBoolean("demo")==true)"Demo edition · " else "")+
                                    visible.size+(if(visible.size==1)" story" else " stories"))
                            }
                            if(visible.size>1) TextButton(onClick={
                                val choice=if(headlines)"full" else "headlines"
                                layout=choice
                                read(null)
                                b.connection.edit().putString("brief.layout",choice).apply()
                            }){Text(if(headlines)"Full edition" else "Headlines")}
                        }
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        options.forEach { t->FilterChip(selected=filter==t,onClick={selectTopic(t)},label={Text(t)}) }
                    }
                    if(filter!="Saved") edition?.arr("gaps")?.texts()?.takeIf { it.isNotEmpty() }?.let { gaps->
                        var expanded by rememberSaveable { mutableStateOf(false) }
                        Row(Modifier.fillMaxWidth().clickable(role=Role.Button){expanded=!expanded}
                            .semantics { stateDescription=if(expanded)"Expanded" else "Collapsed" }.heightIn(min=48.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Mark(if(expanded)R.drawable.ic_down else R.drawable.ic_chevron,Modifier.size(16.dp),muted)
                            Spacer(Modifier.width(6.dp))
                            Caption(if(gaps.size==1)"1 source notice" else "${gaps.size} source notices")
                        }
                        if(expanded)Caption(gaps.joinToString("\n"))
                    }
                    if(visible.isEmpty())Body(if(filter=="Saved")"Bookmarked stories appear here." else "No stories available for this selection.")
                    visible.forEachIndexed { i,s->
                        val topic=s.optString("topic")
                        if(headlines){
                            key(s.getString("url")){Headline(b,s,lead=filter=="All" && i==0){read(s.getString("url"))}}
                        }else{
                            if(filter=="All"){
                                if(i==0)Eyebrow("Lead story · "+topic,leaf)
                                else if(i==1 || visible[i-1].optString("topic")!=topic)Eyebrow(topic,leaf)
                            }
                            key(s.getString("url")){ Story(b,d,s,lead=i==0 && filter=="All") }
                        }
                        Rule()
                    }
                }
                if(reading)Surface(modifier=Modifier.align(Alignment.TopCenter),color=paper,shadowElevation=2.dp){
                    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.SpaceBetween,
                        verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={scope.launch{scroll.animateScrollTo(0)}}){Text("Edition start")}
                        Box {
                            TextButton(onClick={choosingTopic=true}){
                                Mark(R.drawable.ic_sliders,Modifier.size(16.dp));Spacer(Modifier.width(5.dp))
                                Text(if(filter=="All")"All topics" else filter)
                            }
                            DropdownMenu(expanded=choosingTopic,onDismissRequest={choosingTopic=false}){
                                options.forEach { topic->DropdownMenuItem(text={Text(topic)},onClick={choosingTopic=false;selectTopic(topic)}) }
                            }
                        }
                    }
                }
            }
        }
    }
    if(prefs)NewsSettings(b){prefs=false}
}

private fun toggleBookmark(b:Book,story:JSONObject){
    val id=identity(story.getString("url"))
    val existing=b.rows("bookmark").firstOrNull { it.item==id }
    if(existing!=null)b.remove(existing) else b.put("bookmark","",id,story.toString())
}

@Composable private fun Headline(b:Book,story:JSONObject,lead:Boolean,open:()->Unit){
    LocalPages.current
    val title=story.getString("title")
    val saved=b.get("bookmark","",identity(story.getString("url"))).isNotBlank()
    val topic=story.optString("topic").ifBlank { "Story" }
    val headline:@Composable ()->Unit={
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.Top){
            Column(Modifier.weight(1f).clickable(role=Role.Button,onClick=open).heightIn(min=48.dp)
                .padding(vertical=6.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                Eyebrow(if(lead)"Lead story · "+topic else topic,leaf)
                Text(title,Modifier.semantics { heading() },fontFamily=FontFamily.Serif,color=ink,
                    fontSize=if(lead)26.sp else 21.sp,lineHeight=if(lead)30.sp else 25.sp)
                val summary=story.optString("change")
                if(lead && summary.isNotBlank() && summary!=title)
                    Text(summary,color=muted,fontSize=14.sp,lineHeight=19.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
            }
            IconToggleButton(checked=saved,onCheckedChange={toggleBookmark(b,story)}){
                Icon(androidx.compose.ui.res.painterResource(if(saved)R.drawable.ic_check else R.drawable.ic_save),
                    if(saved)"Remove bookmark for "+title else "Bookmark "+title,tint=leaf)
            }
        }
    }
    if(lead) Surface(color=MaterialTheme.colorScheme.primaryContainer,shape=RoundedCornerShape(16.dp)){
        Box(Modifier.padding(start=15.dp,end=4.dp,top=8.dp,bottom=10.dp)){headline()}
    } else headline()
}

@Composable private fun StoryReader(b:Book,d:LocalDate,stories:List<JSONObject>,index:Int,fullKey:String,editionLabel:String,read:(String?)->Unit){
    val story=stories[index]
    val url=story.getString("url")
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick={read(null)}){Mark(R.drawable.ic_back,Modifier.size(16.dp));Text("Headlines")}
            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){Caption("${index+1} of ${stories.size}")}
            listOf(-1 to "Previous story",1 to "Next story").forEach { (step,label)->
                IconButton(enabled=index+step in stories.indices,onClick={read(stories[index+step].getString("url"))}){
                    Icon(androidx.compose.ui.res.painterResource(if(step<0)R.drawable.ic_back else R.drawable.ic_arrow),label)
                }
            }
        }
        val motion=DisplayOption.Motion.enabled() && ValueAnimator.areAnimatorsEnabled()
        val progress by animateFloatAsState((index+1f)/stories.size,if(motion)tween(240) else snap(),label="Story position")
        LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth().height(3.dp),color=leaf,trackColor=line)
        key(url){
            val scroll=rememberBriefScroll(b,fullKey+".story."+identity(url),true)
            Screen(scroll){
                Eyebrow(listOf(editionLabel,story.optString("topic")).filter(String::isNotBlank).joinToString(" · "),leaf)
                Story(b,d,story,lead=true)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable fun Story(b:Book,d:LocalDate,s:JSONObject,lead:Boolean){
    LocalPages.current
    var researching by rememberSaveable(s.optString("url")) { mutableStateOf(false) }
    if(researching) ResearchSheet(b,d.toString(),s.optString("title")){researching=false}
    val id=identity(s.getString("url"))
    val saved=b.get("bookmark","",id).isNotBlank()
    val added=b.get("note",d.toString(),id).isNotBlank()
    Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text(s.getString("title"),Modifier.semantics { heading() },fontFamily=FontFamily.Serif,color=ink,
            fontSize=if(lead)32.sp else 25.sp,lineHeight=if(lead)37.sp else 31.sp,letterSpacing=(-.45).sp)
        Caption(s.optString("status")+"  ·  "+s.optString("date").ifBlank { "Release date unverified" })
        for((k,label) in listOf("what" to "What shipped","change" to "What changed","why" to "Why it matters","try" to "Try it")){
            val value=s.optString(k)
            if(value.isBlank() || k=="what" && value==s.getString("title"))continue
            if(k=="why"){
                Surface(color=MaterialTheme.colorScheme.primaryContainer,shape=RoundedCornerShape(12.dp)){
                    Column(Modifier.fillMaxWidth().padding(14.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                        Eyebrow(label,MaterialTheme.colorScheme.onPrimaryContainer);Body(value)
                    }
                }
            } else {
                Column(verticalArrangement=Arrangement.spacedBy(3.dp)){Text(label,color=leaf,fontSize=13.sp,fontWeight=FontWeight.SemiBold);Body(value)}
            }
        }
        Caption(s.optString("access"));Web("Primary source",s.getString("url"))
        Action("Research this story"){researching=true}
        s.arr("links").objects().filter { it.getString("url")!=s.getString("url") }.forEach { Web(it.getString("title"),it.getString("url")) }
        FlowRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            TextButton(onClick={
                toggleBookmark(b,s)
            }){Mark(if(saved)R.drawable.ic_check else R.drawable.ic_save,Modifier.size(16.dp));Spacer(Modifier.width(5.dp));Text(if(saved)"Bookmarked" else "Bookmark")}
            TextButton(enabled=!added,onClick={b.put("note",d.toString(),id,s.getString("title")+"\n"+s.getString("url"))}){
                Mark(if(added)R.drawable.ic_check else R.drawable.ic_journal,Modifier.size(16.dp));Spacer(Modifier.width(5.dp));Text(if(added)"In journal" else "Save to journal")
            }
        }
    }
}

