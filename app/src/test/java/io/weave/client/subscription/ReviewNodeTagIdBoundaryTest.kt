package io.weave.client.subscription
import org.junit.Assert.*
import org.junit.Test
class ReviewNodeTagIdBoundaryTest {
 @Test fun exactIdAsciiBoundaryAndInvalidRows(){
  val accepted=listOf("A","z","0","_","-","Aa0_-".repeat(19)+"X")
  for(id in accepted)assertEquals(mapOf(id to "Tag"),ReviewNodeTags.decode("$id\tTag"))
  for(row in listOf("\tTag","abc","abc\t","abc\tTag\textra","é\tTag","a.\tTag","a \tTag",
       "x".repeat(97)+"\tTag","x\tA\r\nx\tB","x\tA\n","x\tA\r")){
    assertThrows(IllegalArgumentException::class.java){ReviewNodeTags.decode(row)}
  }
 }
 @Test fun orderAndCrLfSemanticsRetained(){
  val rows="z\tWork\r\na\t中国\rb\tCafé"
  assertEquals(listOf("z","a","b"),ReviewNodeTags.decode(rows).keys.toList())
  assertEquals("a\t中国\nb\tCafé\nz\tWork",ReviewNodeTags.encode(ReviewNodeTags.decode(rows)))
 }
}
