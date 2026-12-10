package com.aly.sahlsync;

import org.junit.Test;
import java.io.File;
import java.util.*;
import java.util.regex.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

public final class ArabicOrthographyTest {
 private static final Pattern WORD = Pattern.compile("[\\u0621-\\u064A]+");
 private static final Pattern FORMAT = Pattern.compile("%(?:\\d+\\$)?[-#+ 0,(<]*\\d*(?:\\.\\d+)?[tT]?[a-zA-Z%]");
 private static final Set<String> BAD = new HashSet<>(Arrays.asList(
  "اعدادات","الاعدادات","اشعارات","الاشعارات","اضافة","الغاء","اغلاق","انشاء",
  "ايقاف","اظهار","اخفاء","اعادة","ارسال","اذن","امس","او","اكثر","اقل",
  "افضل","اسبوع","اخرى","أخري","المزامنه","استعاده","اضافه","إضافه","اللغه","الي","إلي"));
 private static Map<String,String> read(String locale) throws Exception {
  File file = new File("src/main/res/"+locale+"/strings.xml");
  if (!file.isFile()) file = new File("app",file.getPath());
  DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
  factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
  NodeList nodes = factory.newDocumentBuilder().parse(file).getDocumentElement().getChildNodes();
  Map<String,String> result = new TreeMap<>();
  for(int i=0;i<nodes.getLength();i++) {
   if (!(nodes.item(i) instanceof Element)) continue;
   Element e=(Element)nodes.item(i);
   String key=e.getTagName()+":"+e.getAttribute("name");
   if(e.getTagName().equals("string")) add(result,key,e.getTextContent());
   else if(e.getTagName().equals("string-array") || e.getTagName().equals("plurals")) {
    NodeList items=e.getElementsByTagName("item");
    for(int j=0;j<items.getLength();j++){
     Element item=(Element)items.item(j);
     add(result,key+":"+(e.getTagName().equals("plurals")?item.getAttribute("quantity"):j),item.getTextContent());
    }
   }
  }
  return result;
 }
 private static void add(Map<String,String> map,String key,String value){
  if(map.put(key,value)!=null) throw new AssertionError("Duplicate: "+key);
 }
 private static List<String> tokens(String value){
  List<String> result=new ArrayList<>();
  Matcher m=FORMAT.matcher(value);
  while(m.find()) result.add(m.group());
  Collections.sort(result);
  return result;
 }
 @Test public void arabicQualityAndParity() throws Exception {
  Map<String,String> en=read("values"), ar=read("values-ar");
  org.junit.Assert.assertEquals("Resource keys and forms",en.keySet(),ar.keySet());
  List<String> errors=new ArrayList<>();
  for(Map.Entry<String,String> entry:ar.entrySet()){
   String key=entry.getKey(), value=entry.getValue();
   if(!tokens(en.get(key)).equals(tokens(value))) errors.add(key+": placeholder mismatch");
   Matcher words=WORD.matcher(value.replaceAll("[\\u064B-\\u0652]",""));
   while(words.find()){
    String word=words.group();
    if(BAD.contains(word)||((word.startsWith("و")||word.startsWith("ف"))&&BAD.contains(word.substring(1))))
     errors.add(key+": misspelling "+word);
   }
   if(Pattern.compile("[\\p{IsArabic}][,;?]|[,;?]\\s*[\\p{IsArabic}]").matcher(value).find())
    errors.add(key+": use Arabic punctuation");
  }
  org.junit.Assert.assertTrue(String.join("\n",errors),errors.isEmpty());
 }
}
