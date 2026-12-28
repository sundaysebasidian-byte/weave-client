package io.weave.client.ui
import io.weave.client.domain.Subscription
import io.weave.client.subscription.SubscriptionReviewRequiredException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
class SubscriptionRefreshCancellationTest {
 @Test fun retiredLastProviderIoFailureCannotPublish()=retiredProvider("io")
 @Test fun retiredLastProviderReviewCannotPublish()=retiredProvider("review")
 @Test fun retiredLastProviderReturnCannotPublish()=retiredProvider("return")
 private fun retiredProvider(mode:String)=runBlocking {
  val source=Subscription("fixture","provider",1,remote=true)
   val events=mutableListOf<String>()
   var updates=0
   val child=launch {
    SubscriptionRefreshBatch.run(listOf(source),{
      currentCoroutineContext()[Job]!!.cancel()
      when(mode){
        "io"->throw java.io.IOException("fixture canceled provider")
        "review"->throw SubscriptionReviewRequiredException()
      }
    },{updates++}) { current,outcome -> events += if(current!=null) "start" else "outcome:${outcome.results.size}" }
   }
   child.join()
   assertEquals("mode=$mode",listOf("start"),events)
   assertEquals(0,updates)
 }
 @Test fun ownerRetiredByCurrentCallbackDoesNotStartRefresh()=runBlocking {
  var calls=0; val source=Subscription("fixture","provider",1,remote=true)
  lateinit var child:Job
  child=launch(start=CoroutineStart.LAZY){
    SubscriptionRefreshBatch.run(listOf(source),{calls++},{}){current,_->if(current!=null) child.cancel()}
  }
  child.start();child.join();assertEquals(0,calls)
 }
}
