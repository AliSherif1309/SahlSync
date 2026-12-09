package com.aly.sahlsync;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Local launcher discovery only; independent of sync and Union data providers. */
final class SahlUnion {
 static final String ACTION = "com.sahl.action.UNION_APP";
 private static final String LABEL = "com.sahl.union.short_label";
 private static final String ORDER = "com.sahl.union.order";
 private static final String[] NAMES = {"phone", "contacts", "messages", "camera", "gallery", "adhan", "tasks", "voice", "tools", "pdf", "files", "sync"};
 private static final int[] LABELS = {R.string.union_phone, R.string.union_contacts, R.string.union_messages, R.string.union_camera, R.string.union_gallery, R.string.union_adhan, R.string.union_tasks, R.string.union_voice, R.string.union_tools, R.string.union_pdf, R.string.union_files, R.string.union_sync};
 private static final int[] ORDERS = {10,20,30,40,50,60,70,80,90,100,105,110};
 static final class Entry {
  final String pkg, label;
  final int order;
  final Intent launch;
  Entry(String pkg,String label,int order,Intent launch){
   this.pkg=pkg;this.label=label;this.order=order;this.launch=launch;
  }
 }
 private static int legacyIndex(String pkg){
  for(int i=0;i<NAMES.length;i++){
   if(pkg.equals("com.sahl."+NAMES[i])||pkg.equals("com.aly.sahl"+NAMES[i])||pkg.equals("com.sahl.sahl"+NAMES[i]))return i;
  }
  return -1;
 }
 @SuppressWarnings("deprecation")
 private static List<ResolveInfo> query(PackageManager pm){
  Intent intent=new Intent(ACTION).addCategory(Intent.CATEGORY_DEFAULT);
  int flags=PackageManager.GET_META_DATA|PackageManager.MATCH_DEFAULT_ONLY;
  if(Build.VERSION.SDK_INT>=33)return pm.queryIntentActivities(intent,PackageManager.ResolveInfoFlags.of(flags));
  return pm.queryIntentActivities(intent,flags);
 }
 static List<Entry> discover(Activity context){
  PackageManager pm=context.getPackageManager();
  Map<String,Entry> found=new HashMap<>();
  for(ResolveInfo resolved:query(pm)){
   ActivityInfo info=resolved.activityInfo;
   if(info==null||!info.exported||!info.enabled||info.packageName.equals(context.getPackageName()))continue;
   Bundle meta=info.metaData;
   int legacy=legacyIndex(info.packageName);
   String label=legacy>=0?context.getString(LABELS[legacy]):String.valueOf(resolved.loadLabel(pm));
   int order=legacy>=0?ORDERS[legacy]:Integer.MAX_VALUE;
   if(meta!=null){
    int id=meta.getInt(LABEL,0);
    if(id!=0)try{
     android.content.res.Resources resources=pm.getResourcesForApplication(info.applicationInfo);
     android.content.res.Configuration configuration=new android.content.res.Configuration(resources.getConfiguration());
     configuration.setLocales(context.getResources().getConfiguration().getLocales());
     android.content.res.Resources localized=new android.content.res.Resources(resources.getAssets(),resources.getDisplayMetrics(),configuration);
     String value=localized.getString(id);
     if(!value.trim().isEmpty())label=value;
    }catch(PackageManager.NameNotFoundException|android.content.res.Resources.NotFoundException ignored){}
    order=meta.getInt(ORDER,order);
   }
   Intent launch=new Intent(ACTION).addCategory(Intent.CATEGORY_DEFAULT).setComponent(new ComponentName(info.packageName,info.name));
   Entry entry=new Entry(info.packageName,label,order,launch);
   Entry previous=found.get(entry.pkg);
   if(previous==null||entry.order<previous.order||(entry.order==previous.order&&entry.launch.getComponent().getClassName().compareTo(previous.launch.getComponent().getClassName())<0))found.put(entry.pkg,entry);
  }
  for(int i=0;i<NAMES.length;i++){
   for(String pkg:new String[]{"com.sahl."+NAMES[i],"com.aly.sahl"+NAMES[i],"com.sahl.sahl"+NAMES[i]}){
    if(pkg.equals(context.getPackageName())||found.containsKey(pkg))continue;
    Intent launch=pm.getLaunchIntentForPackage(pkg);
    if(launch!=null)found.put(pkg,new Entry(pkg,context.getString(LABELS[i]),ORDERS[i],launch));
   }
  }
  Collator collator=Collator.getInstance(context.getResources().getConfiguration().getLocales().get(0));
  List<Entry> entries=new ArrayList<>(found.values());
  entries.sort(Comparator.comparingInt((Entry e)->e.order).thenComparing(e->e.label,collator).thenComparing(e->e.pkg));
  return entries;
 }
 static void render(Activity context,LinearLayout row){
  row.removeAllViews();
  List<Entry> entries=discover(context);
  if(entries.isEmpty()){
   row.addView(SahlTheme.label(context,context.getString(R.string.union_empty),14,SahlTheme.MUTED));
   return;
  }
  for(Entry entry:entries){
   TextView tile=SahlTheme.label(context,entry.label,14,0xFFFFFFFF);
   tile.setGravity(Gravity.CENTER);
   tile.setSingleLine(true);
   tile.setMinimumWidth(SahlTheme.dp(context,56));
   tile.setPadding(SahlTheme.dp(context,12),0,SahlTheme.dp(context,12),0);
   GradientDrawable bg=new GradientDrawable();
   bg.setColor(0xFF0E4D3B);
   bg.setCornerRadius(SahlTheme.dp(context,14));
   bg.setStroke(Math.max(1,Math.round(1.5f*context.getResources().getDisplayMetrics().density)),0xFFD4A359);
   tile.setBackground(bg);
   tile.setFocusable(true);
   tile.setOnClickListener(v->{
    try{context.startActivity(entry.launch);}
    catch(android.content.ActivityNotFoundException|SecurityException e){
     Toast.makeText(context,R.string.union_unavailable,Toast.LENGTH_SHORT).show();
    }
   });
   LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-2,SahlTheme.dp(context,56));
   params.setMarginEnd(SahlTheme.dp(context,8));
   row.addView(tile,params);
  }
 }
}
