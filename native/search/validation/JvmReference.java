// Android's Kotlin String.contains(ignoreCase=true) delegates aligned substring checks to regionMatches.
import java.util.*;
class JvmReference {
    static boolean has(String h, String n) {
        for (int i=0;i<=h.length()-n.length();i++) if(h.regionMatches(true,i,n,0,n.length())) return true;
        return false;
    }
    public static void main(String[] args) {
        String[] a={"Music","编辑器","Kelvin","İstanbul","ſafe","Σς","𐐀","Café","Editor"};
        String[] queries={"muSic","k","i","s","σ","𐐨","fé","编辑","app.17","missing","",".","tOr","app."};
        var out=new StringBuilder();
        for(int i=0;i<2048;i++) {
            String l=a[i%a.length]+" "+i,p="com.example.app."+i;
            for(int j=0;j<queries.length;j++){
                String q=queries[j];
                if(has(l,q)||has(p,q)) out.append(i).append(':').append(j).append('\n');
            }
        }
        System.out.print(out);
    }
}
