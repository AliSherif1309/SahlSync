package com.aly.sahlsync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

public final class ResourceParityTest {
 private static final Pattern FORMAT=Pattern.compile("%(?:([1-9][0-9]*)\\$)?[-#+ 0,(<]*[0-9]*(?:\\.[0-9]+)?([a-zA-Z%])");
 private static Map<String,Map<String,String>> read(String path)throws Exception{
  DocumentBuilderFactory factory=DocumentBuilderFactory.newInstance();
  factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
  Document document=factory.newDocumentBuilder().parse(new File(path));
  Map<String,Map<String,String>> resources=new TreeMap<>();
  NodeList nodes=document.getDocumentElement().getChildNodes();
  for(int i=0;i<nodes.getLength();i++){
   Node node=nodes.item(i);if(!(node instanceof Element))continue;
   Element element=(Element)node;String type=element.getTagName();
   if(!type.equals("string")&&!type.equals("plurals")&&!type.equals("string-array"))continue;
   String key=type+":"+element.getAttribute("name");
   Map<String,String> forms=new TreeMap<>();
   if(type.equals("string"))forms.put("value",element.getTextContent());
   else{NodeList items=element.getElementsByTagName("item");for(int j=0;j<items.getLength();j++){
    Element item=(Element)items.item(j);forms.put(type.equals("string-array")?String.valueOf(j):item.getAttribute("quantity"),item.getTextContent());
   }}
   assertTrue("Duplicate resource: "+key,resources.put(key,forms)==null);
  }
  return resources;
 }
 private static TreeSet<String> placeholders(String value){
  TreeSet<String> result=new TreeSet<>();Matcher matcher=FORMAT.matcher(value);
  while(matcher.find())if(!"%".equals(matcher.group(2)))result.add(matcher.group(1)+":"+matcher.group(2));
  return result;
 }
 @Test public void englishAndArabicHaveMatchingKeysAndPlaceholders()throws Exception{
  Map<String,Map<String,String>> english=read("src/main/res/values/strings.xml");
  Map<String,Map<String,String>> arabic=read("src/main/res/values-ar/strings.xml");
  assertEquals(english.keySet(),arabic.keySet());
  for(String key:english.keySet()){
   Map<String,String> en=english.get(key),ar=arabic.get(key);
   assertTrue(key+" must have an other plural",!key.startsWith("plurals:")||(en.containsKey("other")&&ar.containsKey("other")));
   if(key.startsWith("string-array:")){
    assertEquals(key+" item count",en.size(),ar.size());
    for(String index:en.keySet())assertEquals(key+" item "+index,placeholders(en.get(index)),placeholders(ar.get(index)));
    continue;
   }
   TreeSet<String> expected=placeholders(en.values().iterator().next());
   for(String value:en.values())assertEquals(key,expected,placeholders(value));
   for(String value:ar.values())assertEquals(key,expected,placeholders(value));
  }
 }
}
