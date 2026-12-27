package com.sewerpro.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import com.google.android.gms.tasks.Tasks;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import android.widget.*;
import androidx.core.content.FileProvider;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SewerPipeScanActivity extends Activity {
 private static final int CAM=9401,GALLERY=9402,PDF=9403;
 private Uri imageUri; private boolean selectedPdf=false; private ImageView preview; private TextView status;
 private EditText start,end,raw,rows;
 private static final Pattern ID=Pattern.compile("(?i)(?:MH|M\\.H|MANHOLE|منهول|م\\s*ه)\\s*[-_#:]?\\s*([0-9٠-٩۰-۹]{1,4})");
 private static final Pattern NUM=Pattern.compile("[-+]?[0-9٠-٩۰-۹]+(?:[.,٫][0-9٠-٩۰-۹]+)?");
 @Override public void onCreate(Bundle b){super.onCreate(b);
  getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
  LinearLayout root=new LinearLayout(this);root.setOrientation(1);root.setPadding(12,8,12,8);root.setBackgroundColor(0xff152231);
  final int baseLeft=12,baseTop=8,baseRight=12,baseBottom=8;
  ViewCompat.setOnApplyWindowInsetsListener(root,(view,insets)->{
   int navBottom=insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom;
   view.setPadding(baseLeft,baseTop,baseRight,baseBottom+navBottom+(int)(12*getResources().getDisplayMetrics().density));
   return insets;
  });
  ScrollView scroll=new ScrollView(this);scroll.setFillViewport(false);
  LinearLayout content=new LinearLayout(this);content.setOrientation(1);
  TextView title=label("مسح مخطط شبكة الصرف الصحي",20);title.setGravity(Gravity.CENTER);content.addView(title);
  preview=new ImageView(this);preview.setAdjustViewBounds(true);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);content.addView(preview,new LinearLayout.LayoutParams(-1,0,2));
  status=label("صوّر المخطط بدقة أو اختر صورة واضحة، ثم اقرأ النص وراجع القيم.",13);content.addView(status);
  LinearLayout actions=new LinearLayout(this);actions.setOrientation(LinearLayout.HORIZONTAL);actions.setWeightSum(3);
  Button cam=button("📷 كاميرا",0xffa3263c),gal=button("🖼️ صورة",0xff285b86),pdf=button("📑 PDF",0xff6a4c93);
  for(Button actionButton:new Button[]{cam,gal,pdf}){styleScannerButton(actionButton);LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(0,-2,1);bp.setMargins(4,4,4,4);actions.addView(actionButton,bp);}content.addView(actions);
  LinearLayout range=new LinearLayout(this);start=edit("منهولة البداية MH-01");end=edit("منهولة النهاية MH-05");range.addView(start,new LinearLayout.LayoutParams(0,-2,1));range.addView(end,new LinearLayout.LayoutParams(0,-2,1));content.addView(range);
  Button read=button("قراءة المخطط واستخراج المناهيل",0xffc77b13);styleScannerButton(read);
  content.addView(label("النص المقروء (قابل للتصحيح):",13));raw=edit("النص المستخرج");raw.setMinLines(3);raw.setGravity(Gravity.TOP);raw.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);content.addView(raw,new LinearLayout.LayoutParams(-1,-2));
  content.addView(label("راجع وعدّل الصفوف: اسم المنهول، المسافة من السابق بالمتر، منسوب IL بالمتر",13));rows=edit("MH-01,0,100.000");rows.setMinLines(4);rows.setGravity(Gravity.TOP);rows.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);content.addView(rows,new LinearLayout.LayoutParams(-1,-2));
  scroll.addView(content,new ScrollView.LayoutParams(-1,-2));
  root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
  Button approve=button("اعتماد وإرسال إلى جدول المناهيل",0xff27834b);styleScannerButton(approve);
  LinearLayout bottomActions=new LinearLayout(this);bottomActions.setOrientation(LinearLayout.HORIZONTAL);bottomActions.setGravity(Gravity.CENTER_VERTICAL);bottomActions.setWeightSum(2f);
  LinearLayout.LayoutParams actionParams=new LinearLayout.LayoutParams(0,-2,1f);actionParams.setMargins(4,6,4,6);
  bottomActions.addView(approve,new LinearLayout.LayoutParams(actionParams));
  bottomActions.addView(read,new LinearLayout.LayoutParams(actionParams));
  root.addView(bottomActions);
  setContentView(root);
  cam.setOnClickListener(v->takePhoto());
  gal.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("image/*");startActivityForResult(i,GALLERY);});
  pdf.setOnClickListener(v->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType("application/pdf");startActivityForResult(i,PDF);});
  read.setOnClickListener(v->recognize());approve.setOnClickListener(v->approveRows());
 }
 private void styleScannerButton(Button b){b.setAllCaps(false);b.setTextColor(0xffffffff);b.setTextSize(14);b.setTypeface(null,android.graphics.Typeface.BOLD);b.setPadding(10,10,10,10);}
 private TextView label(String s,int size){TextView t=new TextView(this);t.setText(s);t.setTextColor(-1);t.setTextSize(size);t.setPadding(3,6,3,5);return t;}
 private EditText edit(String hint){EditText e=new EditText(this);e.setTextColor(-1);e.setHintTextColor(0xffaab7c5);e.setHint(hint);e.setTextSize(14);return e;}
 private Button button(String s,int c){Button b=new Button(this);b.setText(s);b.setAllCaps(false);b.setTextColor(-1);b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(c));return b;}
 private void takePhoto(){try{File dir=new File(getCacheDir(),"sewer_pipe_photos");if(!dir.exists())dir.mkdirs();File f=new File(dir,"sewer_"+System.currentTimeMillis()+".jpg");f.createNewFile();imageUri=FileProvider.getUriForFile(this,getPackageName()+".fileprovider",f);Intent i=new Intent(MediaStore.ACTION_IMAGE_CAPTURE);i.putExtra(MediaStore.EXTRA_OUTPUT,imageUri);i.setClipData(android.content.ClipData.newRawUri("sewer plan",imageUri));i.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_READ_URI_PERMISSION);startActivityForResult(i,CAM);}catch(Exception e){status.setText("تعذر فتح الكاميرا: "+e.getMessage());}}
 @Override protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);if(res!=RESULT_OK)return;try{
  Uri u=req==CAM?imageUri:(data==null?null:data.getData());if(u==null)return;imageUri=u;selectedPdf=req==PDF;
  if(req==GALLERY||req==PDF){try{getContentResolver().takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}}
  if(selectedPdf){preview.setImageDrawable(null);status.setText("تم اختيار ملف PDF. اضغط قراءة المخطط لاستخراج النص من صفحاته.");}
  else{Bitmap bm;try(java.io.InputStream in=getContentResolver().openInputStream(u)){bm=BitmapFactory.decodeStream(in);}if(bm==null)throw new Exception("الصورة غير مقروءة");preview.setImageBitmap(bm);status.setText("تم تحميل الصورة. اضغط قراءة المخطط.");}
 }catch(Exception e){status.setText("تعذر تحميل الملف: "+e.getMessage());}}
 private String digits(String s){return s.replace('٠','0').replace('١','1').replace('٢','2').replace('٣','3').replace('٤','4').replace('٥','5').replace('٦','6').replace('٧','7').replace('٨','8').replace('٩','9').replace('۰','0').replace('۱','1').replace('۲','2').replace('۳','3').replace('۴','4').replace('۵','5').replace('۶','6').replace('۷','7').replace('۸','8').replace('۹','9').replace('٫','.').replace(',','.');}
 private void recognize(){
  if(imageUri==null){status.setText("صوّر المخطط أو اختر صورة أو PDF أولاً.");return;}
  status.setText(selectedPdf?"جارٍ قراءة صفحات ملف PDF...":"جارٍ قراءة الصورة...");
  new Thread(()->{
   StringBuilder combined=new StringBuilder();
   try{
    if(selectedPdf){
     try(ParcelFileDescriptor fd=getContentResolver().openFileDescriptor(imageUri,"r");PdfRenderer renderer=new PdfRenderer(fd)){
      int pages=Math.min(renderer.getPageCount(),12);
      if(pages==0)throw new Exception("ملف PDF فارغ");
      for(int p=0;p<pages;p++){
       try(PdfRenderer.Page page=renderer.openPage(p)){
        int width=Math.max(1,page.getWidth()*2),height=Math.max(1,page.getHeight()*2);
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
        page.render(bitmap,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
        String text=Tasks.await(TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(bitmap,0))).getText();
        bitmap.recycle();if(!text.trim().isEmpty()){combined.append("\\n--- صفحة ").append(p+1).append(" ---\\n").append(text).append("\\n");}
       }
      }
      if(renderer.getPageCount()>12)combined.append("\\nملاحظة: تمت قراءة أول 12 صفحة فقط من الملف.");
     }
    }else{
     InputImage im=InputImage.fromFilePath(this,imageUri);
     combined.append(Tasks.await(TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(im)).getText());
    }
    String result=combined.toString();
    runOnUiThread(()->{raw.setText(result);parse(result);status.setText(result.trim().isEmpty()?"لم يتم العثور على نص واضح. جرّب صورة أوضح أو PDF أوضح.":"اكتملت قراءة "+(selectedPdf?"ملف PDF":"الصورة")+". راجع المناهيل والمسافات ومناسيب IL يدوياً قبل الاعتماد.");});
   }catch(Exception e){runOnUiThread(()->status.setText("تعذرت قراءة الملف: "+e.getMessage()));}
  }).start();
 }
 private void parse(String text){StringBuilder out=new StringBuilder();String[] ls=text.split("\\r?\\n");int count=0;for(String line:ls){Matcher m=ID.matcher(line);if(!m.find())continue;count++;String name="MH-"+digits(m.group(1));Matcher n=NUM.matcher(digits(line));java.util.ArrayList<String> vals=new java.util.ArrayList<>();while(n.find()){String v=n.group();if(!v.equals(digits(m.group(1))))vals.add(v);}String dist=count==1?"0":(vals.size()>1?vals.get(0):"");String il=vals.isEmpty()?"":vals.get(vals.size()-1);out.append(name).append(',').append(dist).append(',').append(il).append('\n');}rows.setText(out.length()>0?out.toString().trim():"لم تُكتشف أرقام المناهيل بوضوح. أدخل الصفوف يدوياً بالصيغة MH-01,0,100.000");}
 private void approveRows(){try{String[] ls=rows.getText().toString().split("\\r?\\n");JSONArray all=new JSONArray();for(String l:ls){String[] p=l.trim().split("[,;\\\\t ]+");if(p.length<3)continue;JSONObject o=new JSONObject();o.put("name",p[0]);o.put("dist",digits(p[1]));o.put("il",digits(p[2]));all.put(o);}if(all.length()<2)throw new Exception("أدخل منهولين على الأقل مع المسافة ومنسوب IL.");String a=start.getText().toString().trim(),b=end.getText().toString().trim();int first=0,last=all.length()-1;for(int i=0;i<all.length();i++){String n=all.getJSONObject(i).getString("name");if(!a.isEmpty()&&n.equalsIgnoreCase(a))first=i;if(!b.isEmpty()&&n.equalsIgnoreCase(b))last=i;}if(last<=first)throw new Exception("حدد بداية ونهاية صحيحتين وبالترتيب.");JSONArray selected=new JSONArray();for(int i=first;i<=last;i++){JSONObject o=new JSONObject(all.getJSONObject(i).toString());if(i==first)o.put("dist","0");selected.put(o);}JSONObject result=new JSONObject();result.put("start",a);result.put("end",b);result.put("rows",selected);setResult(RESULT_OK,new Intent().putExtra("sewer_pipe_rows",result.toString()));finish();}catch(Exception e){status.setText("راجع البيانات: "+e.getMessage());}}
}