package nl.fiechtor.agent;

import java.util.*;

/** Pure wake-phrase expansion and encoding, independent of Android. */
final class KeywordPhrases {
    private static final String[] PREFIXES={"hey", "okay", "ok", "hey uh", "hey um", "okay uh", "okay um", "ok uh", "ok um"};
    static String normalize(String s){return s.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9' -]"," ").replaceAll("\\s+"," ").trim();}
    static List<String> expand(String name,boolean variants,String aliases){
        String base=normalize(name);if(base.isEmpty())throw new IllegalArgumentException("Enter a wake name or phrase.");
        Set<String> phrases=new LinkedHashSet<>();
        if(variants){base=base.replaceFirst("^(hey|okay|ok)( (uh|um))? +","");if(base.isEmpty())throw new IllegalArgumentException("Enter a name after the prefix.");for(String prefix:PREFIXES)phrases.add(prefix+" "+base);}
        else phrases.add(base);
        for(String a:aliases.split("[\\n,;]+")){String p=normalize(a);if(!p.isEmpty())phrases.add(p);}
        return new ArrayList<>(phrases);
    }
    static String encode(List<List<String>> groups,Map<String,String> dict){return encode(groups,dict,null);}
    static String encode(List<List<String>> groups,Map<String,String> dict,float[] thresholds){
        Map<String,Integer> owners=new HashMap<>();StringBuilder out=new StringBuilder();
        for(int i=0;i<groups.size();i++)for(int j=0;j<groups.get(i).size();j++){String phrase=groups.get(i).get(j);
            StringJoiner phones=new StringJoiner(" ");for(String word:phrase.toUpperCase(Locale.ROOT).split(" ")){String p=dict.get(word);if(p==null)throw new IllegalArgumentException("Unknown word: "+word+" (route "+(i+1)+"). Try a phonetic spelling or a common English word.");phones.add(p);}
            String phonesLine=phones.toString();Integer previous=owners.putIfAbsent(phonesLine,i);if(previous!=null){if(previous!=i)throw new IllegalArgumentException("Two routes sound identical: "+phrase);continue;}if(thresholds!=null&&i<thresholds.length&&thresholds[i]>0f)phonesLine+=" #"+String.format(Locale.US,"%.2f",thresholds[i]);out.append(phonesLine).append(" @ROUTE_").append(i).append("_A").append(j).append('\n');
        }
        return out.toString();
    }
}
