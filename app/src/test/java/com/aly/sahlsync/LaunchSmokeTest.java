package com.aly.sahlsync;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertEquals;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={30,34})
public final class LaunchSmokeTest {
 private void checkActivity(Class<? extends Activity> type,String language){
  Context context=RuntimeEnvironment.getApplication();
  try { androidx.work.WorkManager.getInstance(context); }
  catch (IllegalStateException missing) {
   androidx.work.WorkManager.initialize(context,new androidx.work.Configuration.Builder().build());
  }
  Tr.setLanguage(context,language);
  Store.prefs(context).edit().putBoolean("setupSeen",true).putBoolean("backgroundSetupOffered",true).apply();
  Intent intent=new Intent(context,type);
  if(type==SahlCore.CrashActivity.class)intent.putExtra("log","Test report");
  ActivityController<? extends Activity> first=Robolectric.buildActivity(type,intent).create().start().resume().visible();
  assertNotNull(first.get().getWindow().getDecorView());
  assertEquals(language.equals("ar")?android.view.View.LAYOUT_DIRECTION_RTL:android.view.View.LAYOUT_DIRECTION_LTR,first.get().getWindow().getDecorView().getLayoutDirection());
  assertEquals(language,first.get().getResources().getConfiguration().getLocales().get(0).getLanguage());
  assertEquals(language.equals("ar")?android.view.View.LAYOUT_DIRECTION_RTL:android.view.View.LAYOUT_DIRECTION_LTR,first.get().getResources().getConfiguration().getLayoutDirection());
  Bundle state=new Bundle();first.saveInstanceState(state).pause().stop().destroy();
  ActivityController<? extends Activity> second=Robolectric.buildActivity(type,intent).create(state).start().restoreInstanceState(state).resume().visible();
  assertNotNull(second.get().getWindow().getDecorView());
  assertEquals(language.equals("ar")?android.view.View.LAYOUT_DIRECTION_RTL:android.view.View.LAYOUT_DIRECTION_LTR,second.get().getWindow().getDecorView().getLayoutDirection());
  assertEquals(language,second.get().getResources().getConfiguration().getLocales().get(0).getLanguage());
  assertEquals(language.equals("ar")?android.view.View.LAYOUT_DIRECTION_RTL:android.view.View.LAYOUT_DIRECTION_LTR,second.get().getResources().getConfiguration().getLayoutDirection());
  second.pause().stop().destroy();
 }
 @Test public void launchesAndRecreatesInBothLanguages(){
  for(String language:new String[]{"en","ar"}){
   checkActivity(MainActivity.class,language);
   checkActivity(LanActivity.class,language);
   checkActivity(PhoneDataActivity.class,language);
   checkActivity(PcMonitorActivity.class,language);
   checkActivity(SahlCore.CrashActivity.class,language);
  }
 }
 @Test public void fontLoadingHasSafeFallback(){
  Context context=RuntimeEnvironment.getApplication();Tr.setLanguage(context,"ar");
  TextView text=new TextView(context);Fonts.apply(context,text);assertNotNull(text.getTypeface());
 }
}
