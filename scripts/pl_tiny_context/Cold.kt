package tribixbite.cleverkeys
import java.io.File
fun main(){
 val meta=File("m-meta").readLines()
 val slates=File("m-hybrid.tsv").readLines()
 val weights=File("tiny-pl-v3.gz").readBytes()
 val warm=TinyPolishModel.from(weights.inputStream())
 fun pick(i:Int,m:TinyPolishModel):Int {
    val opts=slates[i].substringAfterLast('\t').split(" ").filter{it.isNotBlank()}
    return m.rank(TinyPolishModel.tokens(meta[i].split('\t')[1]),opts)
 }
 val reference=meta.indices.map { pick(it,warm) }
 val times=List(2){mutableListOf<Long>()}
 for(i in 0 until 5000 step 25){
    val model=TinyPolishModel.from(weights.inputStream())
    for(j in i until i+25){
        val t=System.nanoTime()
        check(pick(j,model)==reference[j])
        times[if(i==j)0 else 1].add(System.nanoTime()-t)
    }
 }
 for(group in times){group.sort();println("n="+group.size+" median ns="+group[group.size/2]+" p95 ns="+group[group.size*95/100])}
}
