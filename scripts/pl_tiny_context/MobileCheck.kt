package tribixbite.cleverkeys
import java.io.File
fun main(){
    val model=TinyPolishModel.from(File("tiny-pl-v3.gz").inputStream())
    val meta=File("m-meta").readLines()
    val slates=File("m-hybrid.tsv").readLines()
    check(meta.size==slates.size)
    for (part in listOf("test","lfg")) {
        var mismatch=0
        var n=0
        var base=0
        var changed=0
        var gains=0
        var losses=0
        var extra=0
        val times=mutableListOf<Long>()
        for (i in meta.indices) {
            val (k,left,w,front)=meta[i].split('\t')
            if(part!=k) continue
            val opts=slates[i].substringAfterLast('\t').split(" ").filter{it.isNotBlank()}
            if(opts.take(10).joinToString(" ")!=front) mismatch++
            if(opts.firstOrNull()==w) base++
            val start=System.nanoTime()
            val j=model.rank(TinyPolishModel.tokens(left),opts)
            if(n++>=100) times.add(System.nanoTime()-start)
            if(j>0) {
                changed++
                if(opts.first()==w) losses++
                if(opts[j]==w) gains++
                if(j>=3 && opts[j]==w) extra++
            }
        }
        times.sort()
        println("$part N=$n differentTopTen=$mismatch base=$base changes=$changed gains=$gains losses=$losses beyond3=$extra p50ns="+times[times.size/2]+" p95ns="+times[times.size*95/100])
    }
}
