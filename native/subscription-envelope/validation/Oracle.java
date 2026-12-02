import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.nio.file.*;
class Oracle {
 static String decode(String s) throws CharacterCodingException {
  int i=0;while(i<s.length()&&!space(s.charAt(i)))i++;
  if(i<s.length()){
   var b=new StringBuilder();b.append(s,0,i++);
   for(;i<s.length();i++)if(!space(s.charAt(i)))b.append(s.charAt(i));s=b.toString();
  }
  var decoder=s.indexOf('-')>=0||s.indexOf('_')>=0?Base64.getUrlDecoder():Base64.getDecoder();
  int r=s.length()%4;if(r!=0&&s.endsWith("="))s=s+"=".repeat(4-r);
  byte[] bytes=decoder.decode(s);
  for(byte b:bytes)if(b<0)return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
  return new String(bytes,StandardCharsets.US_ASCII);
 }
 static boolean space(char c){return Character.isWhitespace(c)||Character.isSpaceChar(c);}
 public static void main(String[] args)throws Exception{
  if(args.length==2){String s=Files.readString(Path.of(args[1]));long sink=0;
   for(int j=0;j<60;j++){long start=System.nanoTime();sink+=decode(s).length();if(j>=20)System.out.println(System.nanoTime()-start);}
   if(sink==0)throw new Error();return;}
  var h=HexFormat.of();var in=new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
  for(String line;(line=in.readLine())!=null;)try{System.out.println("ok:"+h.formatHex(decode(new String(h.parseHex(line),StandardCharsets.UTF_8)).getBytes(StandardCharsets.UTF_8)));}
   catch(IllegalArgumentException e){System.out.println("base64");}catch(CharacterCodingException e){System.out.println("utf8");}
 }
}
