package tribixbite.cleverkeys
import java.io.File
fun main(){
 val m=ReviewV5(File("v5.bin").inputStream())
 var gain=0;var loss=0;var other=0
 fun parse(s:String) = s.split(" ").associate { it.substringBeforeLast(":") to it.substringAfterLast(":").toInt() }
 File("pairs51.tsv").forEachLine { row ->
    val (left,word,right,gold)=row.split("\t")
    val g=parse(row.split("\t")[4])
    val h=parse(row.split("\t")[5])
    val evidence=h.mapValues { SwipeEvidence(it.value,g[it.key]?:0) }
    val gesture=ReviewGesture(word,h.keys.take(5).drop(1),evidence)
    val ws=left.split(" ")+word+right.split(" ")
    val result=m.alternative(ws,left.split(" ").size,gesture)
    if(result!=null) when { result==gold->gain++; word==gold->loss++;else->other++ }
 }
 println("Kotlin gains=$gain losses=$loss other=$other")
}
