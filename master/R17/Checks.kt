package com.jarvis.os
fun main(){
 var n=0
 fun c(v:Boolean){check(v){"check ${n+1}"};n++}
 val a=RecallCandidate(1,"سِعْر العبوة ١٢", "decision",1)
 val b=RecallCandidate(2,"سعر الشحن 12", "decision",99)
 val d=RecallCandidate(3,"العبوة سعر 12", "decision",100)
 val items=listOf(a,b,d,a)
 c(RecallPolicy.rank("سعر العبوه 12",items).map{it.id}==listOf(1L,3L,2L))
 c(RecallPolicy.rank("%%",items).isEmpty());c(RecallPolicy.rank("سعر",items,0).isEmpty())
 c(RecallPolicy.rank("١٢",items).size==3);c(RecallPolicy.terms("٥")==listOf("5"))
 c(RecallPolicy.terms("x").isEmpty());c(RecallPolicy.terms("a ".repeat(1000)).isEmpty())
 c(RecallPolicy.terms((10..100).joinToString(" ")).size==8)
 c(RecallPolicy.rank("سعر",items,100).size==3)
 c(LocalSearchPolicy.literalLike("a!_%")=="%a!!!_!%%")
 c(LocalSearchPolicy.query("x".repeat(900)).length==512)
 for(i in -10..110)c(LocalSearchPolicy.limit(i) in 0..100)
 c(LearningPolicy.confidence(ToolRating())==0.0)
 c(LearningPolicy.confidence(ToolRating(20,1))>LearningPolicy.confidence(ToolRating(2,0)))
 c(LearningPolicy.recommend(mapOf(LocalTool.SEARCH to ToolRating(2,0),LocalTool.COMPARE to ToolRating(20,1)))==LocalTool.COMPARE)
 c(LearningPolicy.recommend(mapOf(LocalTool.SEARCH to ToolRating(1,0)))==null)
 c(LearningPolicy.recommend(mapOf(LocalTool.SEARCH to ToolRating(5,5)))==null)
 for(y in 0..20)for(no in 0..20)c(LearningPolicy.confidence(ToolRating(y,no)) in -0.0000001..1.0)
 println("PASS $n recall, query and learning checks")
}
