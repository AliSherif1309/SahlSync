package com.aly.sahlsync;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
import android.widget.*;

/** Tokens shared with SahlTV common/Ui.kt. Keep this palette aligned across Sahl apps. */
final class SahlTheme {
 static final int TOP=Color.parseColor("#0E1A24"), BOTTOM=Color.parseColor("#10261F"),
 PANEL=Color.parseColor("#13241F"), TEXT=Color.parseColor("#EEF3F1"),
 MUTED=Color.parseColor("#8FA39C"), GOLD=Color.parseColor("#E3B85C"), DARK=Color.parseColor("#0B1E1A");
 static int dp(Context c,int n){return Math.round(n*c.getResources().getDisplayMetrics().density);}
 static GradientDrawable rounded(Context c,int color){
  GradientDrawable d=new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(c,18)); return d;
 }
 static TextView label(Context c,String value,int size,int color){
  TextView t=new TextView(c); t.setText(Tr.t(c,value)); t.setTextSize(size); t.setTextColor(color);
  t.setPadding(0,dp(c,6),0,dp(c,6)); Fonts.apply(c,t); return t;
 }
 /** Primary action: gold pill. */
 static Button button(Context c,String title,Runnable click){
  Button b=base(c,title,click);
  b.setTextColor(DARK);
  b.setBackground(ripple(c,GOLD,0,Color.parseColor("#33000000")));
  return b;
 }
 /** Secondary action: outlined pill, so the main action on each screen stands out. */
 static Button secondary(Context c,String title,Runnable click){
  Button b=base(c,title,click);
  b.setTextColor(TEXT);
  b.setBackground(ripple(c,PANEL,Color.parseColor("#2E4A42"),Color.parseColor("#33E3B85C")));
  return b;
 }
 private static Button base(Context c,String title,Runnable click){
  Button b=new Button(c); b.setText(Tr.t(c,title)); b.setAllCaps(false); b.setTextSize(15);
  b.setStateListAnimator(null); b.setMinHeight(dp(c,52)); b.setPadding(dp(c,18),dp(c,10),dp(c,18),dp(c,10));
  LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
  p.setMargins(0,dp(c,5),0,dp(c,5)); b.setLayoutParams(p);
  b.setOnClickListener(v->click.run()); Fonts.apply(c,b); return b;
 }
 private static android.graphics.drawable.Drawable ripple(Context c,int fill,int stroke,int pressed){
  GradientDrawable shape=new GradientDrawable(); shape.setColor(fill); shape.setCornerRadius(dp(c,26));
  if(stroke!=0)shape.setStroke(dp(c,1),stroke);
  return new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(pressed),shape,null);
 }
 /** Rounded card for grouping one folder pair or one section. */
 static LinearLayout card(Context c){
  LinearLayout card=new LinearLayout(c); card.setOrientation(LinearLayout.VERTICAL);
  card.setBackground(rounded(c,PANEL)); int pad=dp(c,16); card.setPadding(pad,pad,pad,pad);
  card.setElevation(dp(c,2));
  LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
  p.setMargins(0,dp(c,8),0,dp(c,8)); card.setLayoutParams(p); return card;
 }
 static TextView badge(Context c,String text,int bgColor,int textColor){
  TextView t=new TextView(c); t.setText(Tr.t(c,text)); t.setTextSize(12); t.setTextColor(textColor);
  GradientDrawable bg=new GradientDrawable(); bg.setColor(bgColor); bg.setCornerRadius(dp(c,10));
  t.setBackground(bg); t.setPadding(dp(c,8),dp(c,3),dp(c,8),dp(c,3));
  Fonts.apply(c,t); return t;
 }
 static ProgressBar progressBar(Context c){
  ProgressBar bar=new ProgressBar(c,null,android.R.attr.progressBarStyleHorizontal);
  bar.setMax(100);
  bar.setProgressTintList(ColorStateList.valueOf(GOLD));
  bar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.parseColor("#2E4A42")));
  LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,dp(c,6));
  p.setMargins(0,dp(c,6),0,dp(c,4)); bar.setLayoutParams(p);
  bar.setVisibility(android.view.View.GONE);
  return bar;
 }
 static Button compactButton(Context c,String title,Runnable click){
  Button b=button(c,title,click);
  b.setMinHeight(dp(c,44)); b.setTextSize(14);
  return b;
 }
 static Button compactSecondary(Context c,String title,Runnable click){
  Button b=secondary(c,title,click);
  b.setMinHeight(dp(c,44)); b.setTextSize(14);
  return b;
 }
 static Button tabButton(Context c,String title,boolean active,Runnable click){
  Button b=new Button(c); b.setText(Tr.t(c,title)); b.setAllCaps(false); b.setTextSize(13);
  b.setStateListAnimator(null); b.setMinHeight(dp(c,48)); b.setPadding(dp(c,6),dp(c,8),dp(c,6),dp(c,8));
  b.setTextColor(active?DARK:MUTED);
  b.setBackground(ripple(c,active?GOLD:Color.TRANSPARENT,0,Color.parseColor("#33E3B85C")));
  LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f);
  p.setMargins(dp(c,3),dp(c,4),dp(c,3),dp(c,4)); b.setLayoutParams(p);
  b.setOnClickListener(v->click.run()); Fonts.apply(c,b); return b;
 }
 static void applySafeInsets(android.view.View view,boolean includeIme){
  final int l=view.getPaddingLeft(),t=view.getPaddingTop(),r=view.getPaddingRight(),b=view.getPaddingBottom();
  view.setOnApplyWindowInsetsListener((v,insets)->{
   int il,it,ir,ib;
   if(android.os.Build.VERSION.SDK_INT>=30){
    int mask=android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout()|(includeIme?android.view.WindowInsets.Type.ime():0);
    android.graphics.Insets ins=insets.getInsets(mask);
    il=ins.left;it=ins.top;ir=ins.right;ib=ins.bottom;
   }else{
    il=insets.getSystemWindowInsetLeft();it=insets.getSystemWindowInsetTop();
    ir=insets.getSystemWindowInsetRight();ib=insets.getSystemWindowInsetBottom();
   }
   v.setPadding(l+il,t+it,r+ir,b+ib);
   return insets;
  });
  view.requestApplyInsets();
 }
 /** Platform dialog with the shared Sahl palette and font. */
 static final class BoundedScrollView extends ScrollView {
  BoundedScrollView(Context c){super(c);}
  @Override protected void onMeasure(int width,int height){
   int max=Math.round(getResources().getDisplayMetrics().heightPixels*0.48f);
   super.onMeasure(width,android.view.View.MeasureSpec.makeMeasureSpec(max,android.view.View.MeasureSpec.AT_MOST));
  }
 }
 static final class SahlDialog extends android.app.Dialog {
  private final java.util.Map<Integer,Button> buttons=new java.util.HashMap<>();
  SahlDialog(Context c){super(c);}
  Button getButton(int which){return buttons.get(which);}
  @Override public void show(){super.show();if(getWindow()!=null)getWindow().setLayout(-1,-2);}
 }
 static final class DialogBuilder {
  private final Context c;
  private CharSequence title,message,positive,negative,neutral;
  private android.content.DialogInterface.OnClickListener positiveClick,negativeClick,neutralClick,itemClick;
  private android.content.DialogInterface.OnMultiChoiceClickListener multiClick;
  private CharSequence[] items;
  private boolean[] checked;
  private int selected=-1;
  private boolean single;
  private boolean cancelable=true;
  private android.view.View custom;
  DialogBuilder(Context context){c=context;}
  DialogBuilder setCancelable(boolean value){cancelable=value;return this;}
  DialogBuilder setTitle(CharSequence value){title=value;return this;}
  DialogBuilder setMessage(CharSequence value){message=value;return this;}
  DialogBuilder setView(android.view.View value){custom=value;return this;}
  DialogBuilder setPositiveButton(CharSequence text,android.content.DialogInterface.OnClickListener click){positive=text;positiveClick=click;return this;}
  DialogBuilder setNegativeButton(CharSequence text,android.content.DialogInterface.OnClickListener click){negative=text;negativeClick=click;return this;}
  DialogBuilder setNeutralButton(CharSequence text,android.content.DialogInterface.OnClickListener click){neutral=text;neutralClick=click;return this;}
  DialogBuilder setItems(CharSequence[] values,android.content.DialogInterface.OnClickListener click){items=values;itemClick=click;return this;}
  DialogBuilder setSingleChoiceItems(CharSequence[] values,int index,android.content.DialogInterface.OnClickListener click){items=values;selected=index;single=true;itemClick=click;return this;}
  DialogBuilder setMultiChoiceItems(CharSequence[] values,boolean[] state,android.content.DialogInterface.OnMultiChoiceClickListener click){items=values;checked=state;multiClick=click;return this;}
  private void action(SahlDialog dialog,LinearLayout actions,int id,CharSequence text,android.content.DialogInterface.OnClickListener click){
   if(text==null)return;
   Button button=id==android.content.DialogInterface.BUTTON_POSITIVE?SahlTheme.button(c,text.toString(),()->{}):SahlTheme.secondary(c,text.toString(),()->{});
   button.setOnClickListener(v->{if(click!=null)click.onClick(dialog,id);dialog.dismiss();});
   actions.addView(button);dialog.buttons.put(id,button);
  }
  SahlDialog create(){
   SahlDialog dialog=new SahlDialog(c);dialog.setCancelable(cancelable);
   LinearLayout panel=new LinearLayout(c);panel.setOrientation(LinearLayout.VERTICAL);panel.setBackground(rounded(c,PANEL));
   int pad=dp(c,20);panel.setPadding(pad,pad,pad,pad);
   if(title!=null)panel.addView(label(c,title.toString(),21,TEXT));
   ScrollView scroller=new BoundedScrollView(c);scroller.setFillViewport(false);
   LinearLayout body=new LinearLayout(c);body.setOrientation(LinearLayout.VERTICAL);
   if(message!=null)body.addView(label(c,message.toString(),15,TEXT));
   if(custom!=null)body.addView(custom);
   if(items!=null)for(int i=0;i<items.length;i++){
    final int index=i;
    if(checked!=null){
     CheckBox box=new CheckBox(c);box.setText(Tr.t(c,items[i]));box.setTextColor(TEXT);box.setChecked(checked[i]);Fonts.apply(c,box);
     box.setOnCheckedChangeListener((v,on)->{checked[index]=on;if(multiClick!=null)multiClick.onClick(dialog,index,on);});body.addView(box);
    }else{
     if(single){RadioButton row=new RadioButton(c);row.setText(Tr.t(c,items[i]));row.setTextColor(TEXT);row.setChecked(i==selected);Fonts.apply(c,row);row.setOnClickListener(v->{if(itemClick!=null)itemClick.onClick(dialog,index);});body.addView(row);}
     else{Button row=secondary(c,items[i].toString(),()->{if(itemClick!=null)itemClick.onClick(dialog,index);dialog.dismiss();});body.addView(row);}
    }
   }
   scroller.addView(body);panel.addView(scroller,new LinearLayout.LayoutParams(-1,-2));
   LinearLayout actions=new LinearLayout(c);actions.setOrientation(LinearLayout.VERTICAL);
   action(dialog,actions,android.content.DialogInterface.BUTTON_POSITIVE,positive,positiveClick);
   action(dialog,actions,android.content.DialogInterface.BUTTON_NEGATIVE,negative,negativeClick);
   action(dialog,actions,android.content.DialogInterface.BUTTON_NEUTRAL,neutral,neutralClick);
   panel.addView(actions);Tr.tree(c,panel);dialog.setContentView(panel);
   android.view.Window window=dialog.getWindow();if(window!=null){window.setBackgroundDrawableResource(android.R.color.transparent);window.setLayout(-1,-2);}
   return dialog;
  }
  SahlDialog show(){SahlDialog dialog=create();dialog.show();if(dialog.getWindow()!=null)dialog.getWindow().setLayout(-1,-2);return dialog;}
 }
 static void applySystemBarAppearance(android.app.Activity activity){
  android.view.Window window=activity.getWindow();
  window.setStatusBarColor(TOP);window.setNavigationBarColor(BOTTOM);
  if(android.os.Build.VERSION.SDK_INT>=30){android.view.WindowInsetsController controller=window.getInsetsController();if(controller!=null)controller.setSystemBarsAppearance(0,android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);}
  else window.getDecorView().setSystemUiVisibility(window.getDecorView().getSystemUiVisibility()&~(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
 }
}
