package com.aly.sahlsync;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.Files;
import java.nio.file.Paths;

public final class UnionProtocolTest {
 @Test public void manifestRegistersDiscovery() throws Exception {
  String xml=new String(Files.readAllBytes(Paths.get("src/main/AndroidManifest.xml")), java.nio.charset.StandardCharsets.UTF_8);
  assertTrue(xml.contains("<queries>"));
  assertTrue(xml.contains("com.sahl.action.UNION_APP"));
  assertTrue(xml.contains("android:name=\"com.sahl.union.short_label\" android:resource=\"@string/union_sync\""));
  assertTrue(xml.contains("android:name=\"com.sahl.union.order\" android:value=\"110\""));
 }
}
