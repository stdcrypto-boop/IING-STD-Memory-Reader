package id.std.memoryreader;
import android.app.*;import android.os.*;import android.hardware.usb.*;import android.content.*;import android.widget.*;import android.view.*;import java.io.*;import java.util.*;
public class MainActivity extends Activity {
 TextView status; UsbManager manager; ListView rows; Button scan,back,cancel,recover; EditText search; Spinner category; ArrayList<FatFiles.Entry> current=new ArrayList<>(); ProgressBar progress; volatile UsbDevice device; volatile UsbInterface iface; UsbDisk disk; volatile FatFiles files; final ArrayDeque<Long> history=new ArrayDeque<>(); long folder=0; volatile boolean busy=false; volatile boolean closed=false; Thread worker;
 final Set<FatFiles.Entry> selection=Collections.newSetFromMap(new IdentityHashMap<>());
 final android.util.LruCache<String,android.graphics.Bitmap> thumbnails=new android.util.LruCache<>(24);
 final java.util.concurrent.ThreadPoolExecutor thumbnailWorker=new java.util.concurrent.ThreadPoolExecutor(
         1,1,0,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.ArrayBlockingQueue<>(12),
         new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
 AlertDialog mediaDialog;
 Button selectedButton, resumeCopy;
 volatile Batch remainingBatch;
 Batch activeBatch;
 interface BatchWork { void run(int[] count)throws IOException; }
 static final class Batch {
     final FatFiles source;
     final BatchWork work;
     final Set<String> complete=new HashSet<>();
     Batch(FatFiles source,BatchWork work){this.source=source;this.work=work;}
 }
 void beginBatch(BatchWork operation){
     if(busy||files==null)return;
     remainingBatch=new Batch(files,operation);
     resumeBatch();
 }
 void resumeBatch(){
     Batch batch=remainingBatch;
     if(busy||batch==null||batch.source!=files||device==null)return;
     resumeCopy.setEnabled(false);
     task(()->{
         int[] count={0,0};
         activeBatch=batch;
         try{batch.work.run(count);remainingBatch=null;showCopySummary(count);}
         catch(InterruptedIOException stopped){
             if(device==null||batch.source!=files)throw stopped;
             String summary="Dijeda • "+batch.complete.size()+" file terverifikasi • "+count[1]+" gagal";
             runOnUiThread(()->{if(!closed)status.setText(summary);});
         }
         finally{activeBatch=null;}
     });
 }
 int dp(float value){return Math.round(value*getResources().getDisplayMetrics().density);}
 void clearRows(){
     if(mediaDialog!=null)mediaDialog.dismiss();
     rows.setAdapter((ListAdapter)null);
     selection.clear();
     thumbnailWorker.getQueue().clear();
     thumbnails.evictAll();
 }
 void detected(){
     if(busy||closed||files!=null||manager==null)return;
     for(UsbDevice reader:manager.getDeviceList().values()){
         for(int i=0;i<reader.getInterfaceCount();i++){
             UsbInterface f=reader.getInterface(i);
             if(f.getInterfaceClass()==8&&f.getInterfaceSubclass()==6&&f.getInterfaceProtocol()==80){
                 status.setText("Card reader OTG terdeteksi • "+String.format(Locale.ROOT,"%04X:%04X",reader.getVendorId(),reader.getProductId()));
                 return;
             }
         }
     }
 }
 @Override protected void onResume(){super.onResume();detected();}
 @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);detected();}
 final String action="id.std.memoryreader.USB_PERMISSION";
 final BroadcastReceiver receiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){if(UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction())){detected();return;}if(Intent.ACTION_BATTERY_LOW.equals(i.getAction())){if(busy&&worker!=null){worker.interrupt();status.setText("Baterai rendah. Menghentikan pembacaan.");}return;}if(UsbManager.ACTION_USB_DEVICE_DETACHED.equals(i.getAction())){UsbDevice removed=i.getParcelableExtra(UsbManager.EXTRA_DEVICE);if(device!=null&&device.equals(removed)){if(mediaDialog!=null)mediaDialog.dismiss();remainingBatch=null;if(busy&&worker!=null)worker.interrupt();else{closeDiskAsync();files=null;current.clear();history.clear();folder=0;clearRows();back.setEnabled(false);}device=null;iface=null;status.setText("Card reader terlepas. Hubungkan kembali setelah proses berhenti.");}return;}if(action.equals(i.getAction())&&!busy&&device!=null){if(manager.hasPermission(device))open();else status.setText("Izin USB ditolak");}}};
 public void onCreate(Bundle b){super.onCreate(b);manager=(UsbManager)getSystemService(USB_SERVICE);IntentFilter filter=new IntentFilter(action);filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);filter.addAction(Intent.ACTION_BATTERY_LOW);if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(receiver,filter);
 LinearLayout l=new LinearLayout(this);l.setOrientation(1);l.setPadding(dp(16),dp(8),dp(16),dp(8));
 l.setOnApplyWindowInsetsListener((view,insets)->{int top=insets.getSystemWindowInsetTop();int bottom=insets.getSystemWindowInsetBottom();view.setPadding(dp(16),top+dp(8),dp(16),bottom+dp(8));return insets;});l.setBackgroundColor(0xff101c28);
 TextView title=new TextView(this);title.setText("IING-STD Memory Reader Pro");title.setTypeface(null,android.graphics.Typeface.BOLD);title.setTextColor(0xff65e4ce);title.setTextSize(25);l.addView(title);
 TextView access=new TextView(this);access.setText("Kartu sumber • hanya baca");access.setTextColor(0xff9cb9c5);l.addView(access);
 status=new TextView(this);status.setTextColor(-1);status.setText("Hubungkan card reader OTG. Mode hanya baca.");l.addView(status);
 scan=new Button(this);scan.setText("Hubungkan & baca memori");l.addView(scan);scan.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Buka kartu memori").setItems(new String[]{"Penyimpanan Android","Akses USB langsung"},(d,w)->{if(w==0)normalPicker();else connect();}).show());scan.setOnLongClickListener(v->{choosePartition();return true;});
 LinearLayout toolsRow=new LinearLayout(this);l.addView(toolsRow);
 Button gallery=new Button(this);gallery.setText("Hasil tersimpan");toolsRow.addView(gallery,new LinearLayout.LayoutParams(0,-2,1));gallery.setOnClickListener(v->recoveredGallery());recover=new Button(this);recover.setText("Pulihkan foto/video");toolsRow.addView(recover,new LinearLayout.LayoutParams(0,-2,1));recover.setOnClickListener(v->confirmRecovery());back=new Button(this);back.setText("Folder sebelumnya");back.setEnabled(false);back.setOnClickListener(v->{if(!history.isEmpty()){folder=history.pop();search.setText("");browse();}});
 LinearLayout navRow=new LinearLayout(this);l.addView(navRow);
 navRow.addView(back,new LinearLayout.LayoutParams(0,-2,1));
 Button diagnostics=new Button(this);diagnostics.setText("Diagnostik");navRow.addView(diagnostics,new LinearLayout.LayoutParams(0,-2,1));
 diagnostics.setOnClickListener(v->showDiagnostics());
 cancel=new Button(this);cancel.setText("Hentikan pembacaan");cancel.setEnabled(false);cancel.setVisibility(View.GONE);l.addView(cancel);cancel.setOnClickListener(v->{if(worker!=null)worker.interrupt();});search=new EditText(this);search.setHint("Cari nama file dalam folder");l.addView(search);category=new Spinner(this);category.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"Semua","Foto","Video","Musik","Dokumen"}));l.addView(category);Button all=new Button(this);all.setText("Salin isi folder");l.addView(all);all.setOnClickListener(v->{
 if(busy||files==null||device==null)return;
 long root=folder;
 String dest="Download/IING STD Memory Reader/Folder-"+System.currentTimeMillis();
 new AlertDialog.Builder(this).setTitle("Salin folder").setMessage("Salin isi folder dan subfolder ke Download?")
 .setNegativeButton("Batal",null).setPositiveButton("Salin",(d,w)->beginBatch(count->copyTree(root,dest,new HashSet<>(),0,count))).show();
 });search.addTextChangedListener(new android.text.TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int c,int f){}public void onTextChanged(CharSequence s,int a,int b,int c){if(!busy)render();}public void afterTextChanged(android.text.Editable e){}});category.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){public void onItemSelected(android.widget.AdapterView<?> p,View v,int i,long id){if(!busy)render();}public void onNothingSelected(android.widget.AdapterView<?> p){}});progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);progress.setVisibility(View.GONE);l.addView(progress);selectedButton=new Button(this);selectedButton.setText("Salin file terpilih");l.addView(selectedButton);
 selectedButton.setOnClickListener(v->copySelection());selectedButton.setEnabled(false);
 resumeCopy=new Button(this);resumeCopy.setText("Lanjutkan salinan batch");resumeCopy.setEnabled(false);
 resumeCopy.setOnClickListener(v->resumeBatch());l.addView(resumeCopy);
 rows=new ListView(this);rows.setDividerHeight(dp(1));rows.setPadding(0,dp(4),0,0);
 l.addView(rows,new LinearLayout.LayoutParams(-1,0,1));setContentView(l);}


 void showDiagnostics(){
     if(busy)return;
     StringBuilder result=new StringBuilder();
     for(UsbDevice reader:manager.getDeviceList().values()){
         result.append(String.format(Locale.ROOT,"USB %04X:%04X%n",reader.getVendorId(),reader.getProductId()));
         for(int n=0;n<reader.getInterfaceCount();n++){
             UsbInterface port=reader.getInterface(n);
             result.append("  Interface ").append(port.getId()).append(" • class ")
                 .append(port.getInterfaceClass()).append('/').append(port.getInterfaceSubclass())
                 .append('/').append(port.getInterfaceProtocol()).append('\n');
         }
     }
     if(result.length()==0)result.append("USB belum terdeteksi.\n");
     if(disk!=null){
         result.append("Logis: ").append(disk.blockSize()).append(" byte × ").append(disk.blockCount())
             .append(" blok\nKapasitas: ").append(formatSize(disk.blockCount()*disk.blockSize())).append('\n');
     }
     if(files!=null)result.append("Filesystem: ").append(files.type()).append(" • LBA ").append(files.start()).append('\n');
     result.append("\n").append(status.getText());
     new AlertDialog.Builder(this).setTitle("Diagnostik kartu").setMessage(result.toString())
         .setPositiveButton("Tutup",null).show();
 }
 void normalPicker(){
 if(busy)return;
 closeDiskAsync();files=null;current.clear();history.clear();clearRows();folder=0;
 Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
 i.setFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);try{startActivityForResult(i,71);}catch(Exception e){status.setText("Pemilih penyimpanan Android tidak tersedia");}
 }
 @Override protected void onActivityResult(int request,int result,Intent data){
 super.onActivityResult(request,result,data);
 if(request!=71||result!=RESULT_OK||data==null||data.getData()==null)return;
 android.net.Uri tree=data.getData();normalBrowse(tree,android.provider.DocumentsContract.getTreeDocumentId(tree),null);
 }
 static class NormalEntry{String id,name,mime;long size,date;boolean directory(){return "vnd.android.document/directory".equals(mime);}}
 void normalBrowse(android.net.Uri tree,String id,Runnable parent){
 if(busy||closed)return;
 task(()->{
 ArrayList<NormalEntry> entries=new ArrayList<>();
 try(android.database.Cursor c=getContentResolver().query(android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree,id),new String[]{"document_id","_display_name","mime_type","_size","last_modified"},null,null,null)){
 if(c==null)throw new IOException("Folder tidak terbaca");
 while(c.moveToNext()){NormalEntry e=new NormalEntry();e.id=c.getString(0);e.name=c.getString(1);if(e.name==null)e.name="recovered";e.mime=c.getString(2);e.size=c.isNull(3)?-1:c.getLong(3);e.date=c.getLong(4);entries.add(e);}
 }
     entries.sort((a,b)->a.directory()!=b.directory()?(a.directory()?-1:1):Long.compare(b.date,a.date));
     runOnUiThread(()->{if(!closed)showNormal(tree,id,parent,entries);});
 });
 }
 void showNormal(android.net.Uri tree,String id,Runnable parent,ArrayList<NormalEntry> entries){
 if(entries.isEmpty()){new AlertDialog.Builder(this).setTitle("Folder tidak terbaca atau kosong").setMessage("Android tidak menemukan file di folder ini. Jika drive meminta format, jangan format. Gunakan Recovery atau reader lain.").setPositiveButton("OK",null).show();return;}
 LinearLayout panel=new LinearLayout(this);panel.setOrientation(1);
 ListView list=new ListView(this);panel.addView(list,new LinearLayout.LayoutParams(-1,0,1));
 Button all=new Button(this);all.setText("Salin semua isi folder");panel.addView(all);
 Button selected=new Button(this);selected.setText("Simpan file terpilih");panel.addView(selected);
 Set<String> checked=new HashSet<>();
 java.util.concurrent.ExecutorService thumbs=new java.util.concurrent.ThreadPoolExecutor(
     1,1,0,java.util.concurrent.TimeUnit.SECONDS,new java.util.concurrent.ArrayBlockingQueue<>(12),
     new java.util.concurrent.ThreadPoolExecutor.DiscardPolicy());
 android.util.LruCache<String,android.graphics.Bitmap> cache=new android.util.LruCache<>(32);
 AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Galeri memori • "+entries.size()+" item").setView(panel).setNegativeButton("Tutup",null).setNeutralButton("Kembali",(d,w)->{if(parent!=null)parent.run();}).create();
 list.setAdapter(new BaseAdapter(){
 public int getCount(){return entries.size();}public Object getItem(int p){return entries.get(p);}public long getItemId(int p){return p;}
 public View getView(int p,View old,android.view.ViewGroup group){
 NormalEntry e=entries.get(p);LinearLayout row=new LinearLayout(MainActivity.this);row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(8,8,8,8);
 ImageView image=new ImageView(MainActivity.this);image.setScaleType(ImageView.ScaleType.CENTER_CROP);row.addView(image,new LinearLayout.LayoutParams(160,110));image.setImageResource(e.directory()?android.R.drawable.ic_menu_agenda:android.R.drawable.ic_menu_gallery);
 TextView name=new TextView(MainActivity.this);name.setText(e.name+(e.directory()?"":(" • "+(e.size<0?"?":formatSize(e.size)))));name.setPadding(12,0,8,0);row.addView(name,new LinearLayout.LayoutParams(0,-2,1));
 CheckBox box=new CheckBox(MainActivity.this);box.setVisibility(e.directory()?View.GONE:View.VISIBLE);box.setChecked(checked.contains(e.id));box.setOnCheckedChangeListener((v,on)->{if(on)checked.add(e.id);else checked.remove(e.id);});row.addView(box);
 android.net.Uri uri=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,e.id);
 if(!e.directory()&&Build.VERSION.SDK_INT>=29&&e.mime!=null&&(e.mime.startsWith("image/")||e.mime.startsWith("video/"))){android.graphics.Bitmap hit=cache.get(e.id);if(hit!=null)image.setImageBitmap(hit);else if(!thumbs.isShutdown())thumbs.submit(()->{try{android.graphics.Bitmap b=getContentResolver().loadThumbnail(uri,new android.util.Size(160,110),null);cache.put(e.id,b);runOnUiThread(()->{if(dialog.isShowing())image.setImageBitmap(b);});}catch(Exception ignored){}});}
 View.OnClickListener click=v->{if(e.directory()){dialog.dismiss();normalBrowse(tree,e.id,()->normalBrowse(tree,id,parent));}else{Intent intent=new Intent(Intent.ACTION_VIEW);intent.setDataAndType(uri,e.mime==null||e.mime.equals("application/octet-stream")?mimeFor(e.name):e.mime);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);try{startActivity(intent);}catch(Exception ex){android.widget.Toast.makeText(MainActivity.this,"Format tidak didukung pemutar HP",0).show();}}};name.setOnClickListener(click);image.setOnClickListener(click);return row;
 }});
 dialog.setOnDismissListener(d->thumbs.shutdownNow());
 all.setOnClickListener(v->{dialog.dismiss();task(()->{if(Build.VERSION.SDK_INT<29)throw new IOException("Membutuhkan Android 10+");int[] count={0};normalCopy(tree,id,"Download/IING STD Memory Reader/Normal-"+System.currentTimeMillis(),0,count);runOnUiThread(()->{if(!closed)status.setText("Selesai: "+count[0]+" file tersalin"+(count.length>1?" | gagal: "+count[1]:""));});});});
 selected.setOnClickListener(v->{if(checked.isEmpty())return;dialog.dismiss();task(()->{if(Build.VERSION.SDK_INT<29)throw new IOException("Membutuhkan Android 10+");String dest="Download/IING STD Memory Reader/Normal-"+System.currentTimeMillis();int[] count={0,0};for(NormalEntry e:entries){if(!checked.contains(e.id))continue;normalCopyOne(tree,e.id,safePart(e.name),e.mime,e.size,dest,count);}showCopySummary(count);});});
 dialog.show();dialog.getWindow().setLayout(-1,-1);
 }

 void normalCopy(android.net.Uri tree,String id,String dest,int depth,int[] count)throws IOException{
 if(depth>32)throw new IOException("Batas kedalaman folder");
 android.net.Uri children=android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree,id);
 String[] cols={"document_id","_display_name","mime_type","_size"};
 try(android.database.Cursor cur=getContentResolver().query(children,cols,null,null,null)){
 if(cur==null)throw new IOException("Folder tidak dapat dibaca");
 while(cur.moveToNext()){
 if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Dibatalkan");
 String child=cur.getString(0),name=safePart(cur.getString(1)),mime=cur.getString(2);
 if("vnd.android.document/directory".equals(mime)){normalCopy(tree,child,dest+"/"+name,depth+1,count);continue;}
 if(count[0]+(count.length>1?count[1]:0)>=10000)throw new IOException("Batas 10000 file");
 normalCopyOne(tree,child,name,mime,cur.isNull(3)?-1:cur.getLong(3),dest,count);
 }}
 }
 void normalCopyOne(android.net.Uri tree,String child,String name,String mime,long size,String dest,int[] count)throws IOException{
     try{normalSave(tree,child,name,mime,size,dest);count[0]++;}
     catch(InterruptedIOException stopped){throw stopped;}
     catch(IOException failure){count[1]++;logFailure(name,failure);}
 }
 void normalSave(android.net.Uri tree,String child,String name,String mime,long size,String dest)throws IOException{

 android.net.Uri source=android.provider.DocumentsContract.buildDocumentUriUsingTree(tree,child);
 saveVerified(dest,name,mime,size,out->{
     try(InputStream in=getContentResolver().openInputStream(source)){
         if(in==null)throw new IOException("File sumber tidak dapat dibuka");
         byte[] buffer=new byte[64*1024];
         for(int n;(n=in.read(buffer))!=-1;){CopyIntegrity.checkCancelled();out.write(buffer,0,n);}
     }
 });
 }
 void recoveredGallery(){
 if(busy)return;
 if(Build.VERSION.SDK_INT<29){status.setText("Galeri membutuhkan Android 10+");return;}
 android.net.Uri base=android.provider.MediaStore.Downloads.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
 ArrayList<String> names=new ArrayList<>();ArrayList<android.net.Uri> uris=new ArrayList<>();ArrayList<String> types=new ArrayList<>();
 String[] columns={"_id","_display_name","mime_type","_size","relative_path"};
 try(android.database.Cursor c=getContentResolver().query(base,columns,"relative_path LIKE ? AND is_pending=0",new String[]{"Download/IING STD Memory Reader/%"},"date_added DESC")){
 if(c!=null)while(c.moveToNext()&&names.size()<2000){names.add(c.getString(1)+" • "+formatSize(c.getLong(3))+"\n"+c.getString(4));uris.add(ContentUris.withAppendedId(base,c.getLong(0)));types.add(c.getString(2));}
 }catch(Exception e){status.setText("Galeri gagal: "+e.getMessage());return;}
 if(names.isEmpty()){new AlertDialog.Builder(this).setTitle("Hasil pemulihan").setMessage("Belum ada file tersimpan yang dapat diakses.").setPositiveButton("Tutup",null).show();return;}
 new AlertDialog.Builder(this).setTitle("Hasil tersimpan ("+names.size()+")").setItems(names.toArray(new String[0]),(d,w)->{
 Intent i=new Intent(Intent.ACTION_VIEW);i.setDataAndType(uris.get(w),types.get(w)==null?"application/octet-stream":types.get(w));i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
 try{startActivity(i);}catch(Exception e){new AlertDialog.Builder(this).setMessage("Tidak ada aplikasi pembuka yang sesuai. File tetap tersimpan di Download.").setPositiveButton("OK",null).show();}
 }).setNegativeButton("Tutup",null).show();
 }
 void confirmRecovery(){if(busy)return;Intent battery=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(battery!=null){int level=battery.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),scale=battery.getIntExtra(BatteryManager.EXTRA_SCALE,100),plug=battery.getIntExtra(BatteryManager.EXTRA_PLUGGED,0);if(level>=0&&scale>0&&level*100/scale<15&&plug==0){status.setText("Baterai di bawah 15%. Isi daya sebelum pemindaian mendalam.");return;}}if(Build.VERSION.SDK_INT<29){status.setText("Pemulihan mendalam membutuhkan Android 10+");return;}if(device==null||iface==null||!manager.hasPermission(device)){status.setText("Hubungkan dan izinkan card reader terlebih dahulu");return;}new AlertDialog.Builder(this).setTitle("Pilih pemulihan (hanya baca)").setItems(new String[]{"Foto JPEG","Video 3GP / MP4 / AVI / MPEG"},(d,w)->new AlertDialog.Builder(this).setTitle("Konfirmasi").setMessage("Pindai seluruh kartu dan simpan kandidat ke Download. Jangan lanjutkan jika kartu rusak fisik atau sering terputus.").setPositiveButton("Mulai",(a,b)->{if(w==0)deepRecovery();else deepVideo();}).setNegativeButton("Batal",null).show()).setNegativeButton("Batal",null).show();}
 String readerKey(){UsbDevice d=device;return d==null?"":d.getVendorId()+":"+d.getProductId()+":"+d.getDeviceName();}
 long suggestedCheckpoint(String key){
 String reader=readerKey();if(reader.isEmpty()||!reader.equals(getPreferences(0).getString(key+"_reader","")))return 0;
 return getPreferences(0).getLong(key,0);
 }
 void saveCheckpoint(String key,long position){
 String reader=readerKey();if(reader.isEmpty())return;
 getPreferences(0).edit().putString(key+"_reader",reader).putLong(key,position).apply();
 }
 void deepVideo(){android.widget.EditText field=new android.widget.EditText(this);field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);field.setText(Long.toString(suggestedCheckpoint("checkpoint_video")));new AlertDialog.Builder(this).setTitle("Sektor awal video").setMessage("0 untuk awal kartu. Posisi terakhir hanya saran. Gunakan 0 jika kartu berbeda. Hentikan jika koneksi tidak stabil.").setView(field).setNegativeButton("Batal",null).setPositiveButton("Mulai",(d,w)->{try{long start=Long.parseLong(field.getText().toString());if(start<0)throw new NumberFormatException();deepVideoFrom(start);}catch(NumberFormatException e){status.setText("Nomor sektor tidak valid");}}).show();}
 void deepVideoFrom(long start){if(busy||device==null||iface==null||!manager.hasPermission(device))return;current.clear();clearRows();history.clear();folder=0;task(()->{if(disk!=null)disk.close();disk=null;files=null;disk=new UsbDisk(MainActivity.this,manager,device,iface);runOnUiThread(()->{if(!closed){progress.setIndeterminate(false);progress.setMax(100);progress.setProgress(0);}});if(start>=disk.blockCount())throw new IOException("Sektor awal di luar kapasitas kartu");VideoRecovery.scan(disk,start,new VideoRecovery.Sink(){VerifiedDownloads pending;int found=0,last=-1;
 public OutputStream open(long offset,String ext,long length)throws IOException{
     ensureSpace(length);
     pending=new VerifiedDownloads(getContentResolver(),"Download/IING STD Memory Reader","candidate_"+offset+"."+ext,mimeFor("x."+ext));
     return pending.open(length,(bytes,total)->{});
 }
 public void finish(boolean valid)throws IOException{
     if(pending==null)return;
     try(VerifiedDownloads entry=pending){if(valid){entry.publish();found++;}}
     finally{pending=null;}
 }
 public void progress(long done,long total){int p=(int)(done*100/total);if(done%2048==0||p!=last)saveCheckpoint("checkpoint_video",Math.max(start,start+done-128));if(p!=last){last=p;int n=found;runOnUiThread(()->{if(!closed){progress.setProgress(p);status.setText("Video "+p+"% | Kandidat: "+n);}});}}});getPreferences(0).edit().remove("checkpoint_video").apply();runOnUiThread(()->{if(!closed)status.setText("Pemindaian video selesai. Periksa kandidat di Download.");});});}
 void deepRecovery(){android.widget.EditText field=new android.widget.EditText(this);field.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);field.setText(Long.toString(suggestedCheckpoint("checkpoint_foto")));new AlertDialog.Builder(this).setTitle("Sektor awal foto").setMessage("Posisi terakhir hanya saran untuk kartu yang sama. Gunakan 0 jika kartu berbeda. Jangan lanjut jika kartu sering terputus.").setView(field).setNegativeButton("Batal",null).setPositiveButton("Mulai",(d,w)->{try{long start=Long.parseLong(field.getText().toString());if(start<0)throw new NumberFormatException();deepRecoveryFrom(start);}catch(NumberFormatException e){status.setText("Nomor sektor tidak valid");}}).show();}
 void deepRecoveryFrom(long start){if(busy||device==null||iface==null||!manager.hasPermission(device))return;current.clear();clearRows();history.clear();folder=0;task(()->{if(disk!=null)disk.close();disk=null;files=null;disk=new UsbDisk(MainActivity.this,manager,device,iface);final int[] found={0};final int[] last={-1};runOnUiThread(()->{if(!closed){progress.setIndeterminate(false);progress.setMax(100);progress.setProgress(0);}});if(start>=disk.blockCount())throw new IOException("Sektor awal di luar kapasitas kartu");JpegRecovery.scan(disk,start,disk.blockCount()-start,new JpegRecovery.Sink(){public void found(long offset,byte[] jpeg)throws IOException{saveRecovered(offset,jpeg);found[0]++;}public void progress(long done,long total){int p=(int)(done*100/total);if(done%2048==0||p!=last[0])saveCheckpoint("checkpoint_foto",Math.max(start,start+done-32768));if(p!=last[0]){last[0]=p;int n=found[0];runOnUiThread(()->{if(!closed){progress.setProgress(p);status.setText("Pemindaian "+p+"% | Foto tersimpan: "+n);}});}}});getPreferences(0).edit().remove("checkpoint_foto").apply();int n=found[0];runOnUiThread(()->{if(!closed)status.setText("Selesai. "+n+" kandidat foto tersimpan di Download.");});});}
 void ensureSpace(long bytes)throws IOException{
 if(bytes<0)throw new IOException("Ukuran file tidak valid");
 File target=Build.VERSION.SDK_INT>=29?android.os.Environment.getExternalStorageDirectory():getFilesDir();
 long available=new StatFs(target.getAbsolutePath()).getAvailableBytes();
 long reserve=64L*1024*1024;
 if(available<reserve||bytes>available-reserve)throw new IOException("Penyimpanan HP tidak cukup. Sisakan minimal 64 MB.");
 }
 void saveRecovered(long offset,byte[] jpeg)throws IOException{
 saveVerified("Download/IING STD Memory Reader","recovered_"+offset+".jpg","image/jpeg",jpeg.length,out->out.write(jpeg));
 }
 void connect(){if(busy)return;if(disk!=null){disk.close();disk=null;}files=null;current.clear();history.clear();folder=0;clearRows();back.setEnabled(false);device=null;iface=null;int n=0;for(UsbDevice d:manager.getDeviceList().values())for(int i=0;i<d.getInterfaceCount();i++){UsbInterface f=d.getInterface(i);if(f.getInterfaceClass()==8&&f.getInterfaceSubclass()==6&&f.getInterfaceProtocol()==80){device=d;iface=f;n++;}}
 if(n!=1){device=null;iface=null;status.setText(n==0?"Card reader SCSI BOT belum terdeteksi":"Hubungkan satu card reader saja");return;}
 if(manager.hasPermission(device))open();else manager.requestPermission(device,PendingIntent.getBroadcast(this,0,new Intent(action).setPackage(getPackageName()),PendingIntent.FLAG_IMMUTABLE));}
 String readFailure(Exception e){
 if(e instanceof InterruptedIOException)return "Pembacaan dihentikan.";
 String message=e.getMessage();if(message==null)message=e.getClass().getSimpleName();
 if(e instanceof FatVolume.InvalidVolume)return message+"\nJangan format kartu. Pemulihan mendalam tersedia jika koneksi stabil.";
 if(message.contains("Sektor ")||message.contains("Transfer USB")||message.contains("Respons USB"))return "Gagal membaca USB: "+message+"\nJangan format. Jika berulang, hentikan pemindaian dan periksa reader.";
 return "Gagal: "+message;
 }
 interface Work{void run()throws Exception;}
 void task(Work work){
     if(busy||closed)return;
     busy=true;selectedButton.setEnabled(false);thumbnailWorker.getQueue().clear();
     recover.setEnabled(false);cancel.setEnabled(true);cancel.setVisibility(View.VISIBLE);search.setEnabled(false);category.setEnabled(false);
     scan.setEnabled(false);back.setEnabled(false);rows.setEnabled(false);
     progress.setIndeterminate(true);progress.setVisibility(View.VISIBLE);
     worker=new Thread(()->{
         try{work.run();}
         catch(Exception e){
             boolean keep=device!=null&&disk!=null&&disk.isReadable();
             if(!keep&&disk!=null){disk.close();disk=null;files=null;}
             runOnUiThread(()->{
                 if(closed)return;
                 if(!keep&&files==null){current.clear();clearRows();history.clear();folder=0;}
                 status.setText(readFailure(e)+(remainingBatch!=null?" • Salinan terverifikasi dipertahankan.":""));
             });
         }finally{
             if((closed||device==null)&&disk!=null){disk.close();disk=null;files=null;}
             runOnUiThread(()->{
                 if(closed)return;
                 if(files==null&&rows.getAdapter()!=null){current.clear();history.clear();folder=0;clearRows();}
                 progress.setVisibility(View.GONE);progress.setIndeterminate(true);
                 busy=false;worker=null;updateSelection();
                 recover.setEnabled(true);cancel.setEnabled(false);cancel.setVisibility(View.GONE);search.setEnabled(true);category.setEnabled(true);
                 scan.setEnabled(true);back.setEnabled(!history.isEmpty());rows.setEnabled(true);
                 resumeCopy.setEnabled(remainingBatch!=null&&remainingBatch.source==files&&device!=null);
             });
         }
     },"Memory Reader IO");
     worker.start();
 }

 void choosePartition(){
 if(busy||device==null||iface==null||!manager.hasPermission(device)){status.setText("Hubungkan card reader dahulu");return;}
 EditText input=new EditText(this);input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);input.setText("0");
 new AlertDialog.Builder(this).setTitle("Pembacaan struktur lanjutan").setMessage("Sektor awal partisi, bukan sektor file. Gunakan hanya jika diketahui. Tidak memformat kartu.").setView(input).setNegativeButton("Batal",null).setPositiveButton("Boot utama",(d,w)->openPartition(input.getText().toString(),false)).setNeutralButton("Boot cadangan",(d,w)->openPartition(input.getText().toString(),true)).show();
 }
 void openPartition(String value,boolean backup){
 if(busy||device==null||iface==null||!manager.hasPermission(device))return;
 final long start;try{start=Long.parseLong(value);if(start<0)throw new NumberFormatException();}catch(NumberFormatException e){status.setText("Sektor tidak valid");return;}
 current.clear();clearRows();history.clear();folder=0;
 task(()->{if(disk!=null)disk.close();disk=null;files=null;disk=new UsbDisk(MainActivity.this,manager,device,iface);files=FatFiles.discoverAt(disk,start,backup);load();});
 }
 void open(){if(busy||device==null||iface==null||!manager.hasPermission(device))return;status.setText("Membuka koneksi USB...");clearRows();current.clear();history.clear();folder=0;task(()->{if(disk!=null)disk.close();disk=null;files=null;disk=new UsbDisk(MainActivity.this,manager,device,iface);long capacity=disk.blockCount()*disk.blockSize();runOnUiThread(()->{if(!closed)status.setText("USB terhubung | "+capacity/1000000+" MB | Mencari struktur folder...");});files=FatFiles.discover(disk);load();});}
 void browse(){if(files==null||device==null){status.setText("Hubungkan kembali card reader");return;}task(()->load());}
 void load()throws IOException{
     if(files==null||device==null)throw new IOException("Card reader tidak terhubung");
     ArrayList<FatFiles.Entry> list=new ArrayList<>();
     files.list(folder,list::add);
     list.sort((x,y)->x.directory!=y.directory?(x.directory?-1:1):x.name.compareToIgnoreCase(y.name));
     FatFiles source=files;
     runOnUiThread(()->{if(closed||device==null||files!=source)return;selection.clear();current=list;render();});
 }

 void render(){
     if(rows==null||files==null||device==null)return;
     FatFiles source=files;
     String query=search.getText().toString().toLowerCase(Locale.ROOT);
     int filter=category.getSelectedItemPosition();
     ArrayList<FatFiles.Entry> visible=new ArrayList<>();
     for(FatFiles.Entry entry:current){
         String name=entry.name.toLowerCase(Locale.ROOT);
         if(name.contains(query)&&(entry.directory||filter<=0||kind(name)==filter))visible.add(entry);
     }
     status.setText(source.type()+" • Partisi LBA "+source.start()+" • "+visible.size()+" item");
     rows.setAdapter(new BaseAdapter(){
         public int getCount(){return visible.size();}
         public Object getItem(int position){return visible.get(position);}
         public long getItemId(int position){return position;}
         public View getView(int position,View convert,ViewGroup parent){
             RawRow row=convert instanceof RawRow?(RawRow)convert:new RawRow();
             FatFiles.Entry entry=visible.get(position);
             row.bind(source,entry);
             return row;
         }
     });
     updateSelection();
 }

 final class RawRow extends LinearLayout {
     final ImageView thumb=new ImageView(MainActivity.this);
     final TextView label=new TextView(MainActivity.this);
     final CheckBox checked=new CheckBox(MainActivity.this);
     RawRow(){
         super(MainActivity.this);
         setGravity(Gravity.CENTER_VERTICAL);
         setPadding(dp(8),dp(6),dp(8),dp(6));
         setMinimumHeight(dp(52));
         setBackgroundColor(0xff182c3c);
         thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
         addView(thumb,new LinearLayout.LayoutParams(dp(48),dp(44)));
         label.setTextColor(0xffe8f4f7);label.setTextSize(14);label.setPadding(dp(12),0,dp(4),0);
         label.setMaxLines(2);label.setEllipsize(android.text.TextUtils.TruncateAt.END);
         addView(label,new LinearLayout.LayoutParams(0,-2,1));
         addView(checked,new LinearLayout.LayoutParams(-2,-2));
     }
     void bind(FatFiles source,FatFiles.Entry entry){
         setTag(entry);
         label.setText(entry.name+(entry.directory?"":"  •  "+formatSize(entry.size)));
         thumb.setImageResource(entry.directory?android.R.drawable.ic_menu_agenda:android.R.drawable.ic_menu_gallery);
         checked.setOnCheckedChangeListener(null);
         checked.setChecked(selection.contains(entry));
         checked.setOnCheckedChangeListener((view,on)->{if(on)selection.add(entry);else selection.remove(entry);updateSelection();});
         View.OnClickListener click=view->openEntry(entry);
         label.setOnClickListener(click);thumb.setOnClickListener(click);
         label.setOnLongClickListener(view->{if(entry.directory)exportFolder(entry);return entry.directory;});
         int type=kind(entry.name.toLowerCase(Locale.ROOT));
         if(!entry.directory&&type<=2&&entry.size>0){
             String key=System.identityHashCode(source)+":"+entry.cluster+":"+entry.size+":"+type;
             android.graphics.Bitmap cached=thumbnails.get(key);
             if(cached!=null){thumb.setImageBitmap(cached);return;}
             if(!thumbnailWorker.isShutdown())thumbnailWorker.execute(()->{
                 if(closed||files!=source||busy)return;
                 try(MediaFile media=source.media(entry)){
                     android.graphics.Bitmap image=type==1?decodePhoto(media,128):videoThumb(media);
                     if(image==null||files!=source)return;
                     thumbnails.put(key,image);
                     runOnUiThread(()->{if(!closed&&getTag()==entry&&files==source)thumb.setImageBitmap(image);});
                 }catch(IOException|RuntimeException ignored){}
             });
         }
     }
 }

 void openEntry(FatFiles.Entry entry){
     if(busy||device==null||files==null)return;
     if(!entry.directory){
         new AlertDialog.Builder(this).setTitle(entry.name)
                 .setPositiveButton("Salin",(d,w)->export(entry))
                 .setNeutralButton("Pratinjau",(d,w)->preview(entry))
                 .setNegativeButton("Tutup",null).show();
         return;
     }
     if(entry.cluster<2||history.contains(entry.cluster)||entry.cluster==folder||history.size()>=128){
         status.setText("Folder tidak valid atau berulang");return;
     }
     history.push(folder);folder=entry.cluster;search.setText("");browse();
 }
 void updateSelection(){
     if(selectedButton==null)return;
     selectedButton.setEnabled(!busy&&!selection.isEmpty());
     selectedButton.setText(selection.isEmpty()?"Salin file terpilih":"Salin "+selection.size()+" item");
 }
 void copySelection(){
     if(busy||files==null||device==null||selection.isEmpty())return;
     List<FatFiles.Entry> entries=new ArrayList<>(selection);
     String path="Download/IING STD Memory Reader/Pilihan-"+System.currentTimeMillis();
     beginBatch(count->{
         for(FatFiles.Entry entry:entries){
             CopyIntegrity.checkCancelled();
             if(entry.directory)copyTree(entry.cluster,path+"/"+safePart(entry.name),new HashSet<>(),0,count);
             else copyOne(entry,path,count);
         }
     });
 }
 String formatSize(long n){return n>=1048576?String.format(Locale.ROOT,"%.1f MB",n/1048576.0):n>=1024?String.format(Locale.ROOT,"%.1f KB",n/1024.0):n+" B";}
 int kind(String n){if(n.matches(".*[.](jpg|jpeg|png|webp|bmp|gif)$"))return 1;if(n.matches(".*[.](mp4|3gp|3g2|mpeg|mpg|mpe|avi|mkv|mov)$"))return 2;if(n.matches(".*[.](mp3|wav|aac|amr|ogg|m4a|mid|midi)$"))return 3;return 4;}
 android.graphics.Bitmap decodePhoto(MediaFile media,int edge)throws IOException{
     android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
     options.inJustDecodeBounds=true;
     android.graphics.BitmapFactory.decodeStream(new BufferedInputStream(media.asStream(),16384),null,options);
     if(options.outWidth<=0||options.outHeight<=0)throw new IOException("Foto tidak dapat didekode");
     options.inSampleSize=1;
     while(Math.max(options.outWidth,options.outHeight)/(long)options.inSampleSize>edge*2L)options.inSampleSize*=2;
     options.inJustDecodeBounds=false;
     return android.graphics.BitmapFactory.decodeStream(new BufferedInputStream(media.asStream(),16384),null,options);
 }
 android.graphics.Bitmap videoThumb(MediaFile media){
     android.media.MediaMetadataRetriever retriever=new android.media.MediaMetadataRetriever();
     try{retriever.setDataSource(media);return retriever.getScaledFrameAtTime(-1,
             android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,128,90);}
     finally{try{retriever.release();}catch(IOException ignored){}}
 }
 void preview(FatFiles.Entry entry){
     if(busy||files==null||device==null)return;
     FatFiles source=files;
     int kind=kind(entry.name.toLowerCase(Locale.ROOT));
     task(()->{
         if(kind==1){
             try(MediaFile media=source.media(entry)){
                 android.graphics.Bitmap image=decodePhoto(media,1024);
                 if(image==null)throw new IOException("Format foto tidak didukung decoder Android");
                 runOnUiThread(()->{if(closed||files!=source)return;
                     ImageView view=new ImageView(this);view.setImageBitmap(image);view.setAdjustViewBounds(true);
                     mediaDialog=new AlertDialog.Builder(this).setTitle(entry.name).setView(view).setPositiveButton("Tutup",null).create();
                     mediaDialog.show();
                 });
             }
         }else if(kind==2){
             MediaFile media=source.media(entry);
             runOnUiThread(()->{if(closed||files!=source){media.close();return;}play(entry.name,media);});
         }else{
             runOnUiThread(()->{if(!closed)status.setText("Salin file untuk dibuka di aplikasi yang sesuai.");});
         }
     });
 }

 void play(String name,MediaFile media){
     SurfaceView surface=new SurfaceView(this);
     android.media.MediaPlayer player=new android.media.MediaPlayer();
     FrameLayout frame=new FrameLayout(this);frame.setMinimumHeight(dp(240));
     frame.addView(surface,new FrameLayout.LayoutParams(-1,dp(240)));
     mediaDialog=new AlertDialog.Builder(this).setTitle(name).setView(frame).setPositiveButton("Tutup",null).create();
     AlertDialog dialog=mediaDialog;
     dialog.setOnDismissListener(d->{player.release();media.close();if(mediaDialog==dialog)mediaDialog=null;});
     final boolean[] started={false};
     surface.getHolder().addCallback(new SurfaceHolder.Callback(){
         public void surfaceCreated(SurfaceHolder holder){
             if(started[0]||!dialog.isShowing())return;started[0]=true;
             try{
                 player.setDataSource(media);player.setDisplay(holder);
                 player.setOnPreparedListener(p->{if(dialog.isShowing())p.start();});
                 player.setOnErrorListener((p,what,extra)->{status.setText("Video tidak dapat diputar (codec atau data file).");dialog.dismiss();return true;});
                 player.prepareAsync();
             }catch(RuntimeException e){status.setText("Video tidak dapat diputar: "+e.getMessage());dialog.dismiss();}
         }
         public void surfaceChanged(SurfaceHolder holder,int format,int width,int height){}
         public void surfaceDestroyed(SurfaceHolder holder){}
     });
     dialog.show();
 }

 void exportFolder(FatFiles.Entry root){
 if(busy||files==null||device==null)return;
 if(Build.VERSION.SDK_INT<29){status.setText("Salin folder membutuhkan Android 10+");return;}
 String dest="Download/IING STD Memory Reader/Folder-"+System.currentTimeMillis()+"/"+safePart(root.name);
 new AlertDialog.Builder(this).setTitle(root.name).setMessage("Salin folder dan subfolder ke Download?")
 .setNegativeButton("Batal",null).setPositiveButton("Salin",(d,w)->beginBatch(count->
         copyTree(root.cluster,dest,new HashSet<>(),0,count))).show();
 }
 String safePart(String name){if(name==null)return "recovered";String n=name.replaceAll("[^\\p{L}\\p{N}._ -]","_").trim();if(n.isEmpty()||n.equals(".")||n.equals(".."))n="recovered";return n.length()>100?n.substring(0,100):n;}
 void copyTree(long cluster,String dest,Set<Long> seen,int depth,int[] count)throws IOException{
 if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cancelled");
 if(depth>128||seen.size()>=100000||!seen.add(cluster))throw new IOException("Batas folder atau rantai berulang");
 ArrayList<FatFiles.Entry> entries=new ArrayList<>();files.list(cluster,entries::add);
 for(FatFiles.Entry e:entries){if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Cancelled");
 if(e.directory){if(e.cluster<2)throw new IOException("Folder tidak valid");copyTree(e.cluster,dest+"/"+safePart(e.name),seen,depth+1,count);}
 else copyOne(e,dest,count);
 }
 }
 void copyOne(FatFiles.Entry entry,String path,int[] count)throws IOException{
     String key=path+"\n"+entry.name+"\n"+entry.cluster+"\n"+entry.size;
     if(activeBatch!=null&&activeBatch.complete.contains(key)){count[0]++;return;}
     try{
         try{copyToDownloads(entry,path);}
         catch(IOException first){
             if(Thread.currentThread().isInterrupted()||disk==null||!disk.recoverTransport())throw first;
             copyToDownloads(entry,path);
         }
         if(activeBatch!=null)activeBatch.complete.add(key);
         count[0]++;
     }catch(InterruptedIOException stopped){throw stopped;}
     catch(IOException failure){
         count[1]++;
         logFailure(entry.name,failure);
         if(disk==null||!disk.isReadable())throw new IOException(
                 count[0]+" file terverifikasi • "+count[1]+" gagal. "+failure.getMessage(),failure);
     }
 }
 void logFailure(String name,IOException failure)throws IOException{
     try(FileOutputStream report=openFileOutput("failed-files.txt",MODE_APPEND)){
         report.write((name+" : "+failure.getMessage()+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
     }
 }
 void showCopySummary(int[] count){
     String summary=count[0]+" file terverifikasi • "+count[1]+" gagal • Download/IING STD Memory Reader";
     runOnUiThread(()->{if(!closed)status.setText(summary);});
 }
 android.net.Uri copyToDownloads(FatFiles.Entry entry,String path)throws IOException{
     String name=safePart(entry.name);
     return saveVerified(path,name,mimeFor(name),entry.size,out->files.copy(entry,out));
 }

 android.net.Uri saveVerified(String path,String name,String mime,long size,VerifiedDownloads.Source source)throws IOException {
     if(Build.VERSION.SDK_INT<29)throw new IOException("Penyimpanan Download memerlukan Android 10+");
     ensureSpace(Math.max(0,size));
     long start=SystemClock.elapsedRealtime();
     long[] last={start-300};
     try(VerifiedDownloads destination=new VerifiedDownloads(getContentResolver(),path,name,
             mime==null?"application/octet-stream":mime)){
         try(OutputStream out=destination.open(size,(written,total)->{
             long now=SystemClock.elapsedRealtime();
             if(now-last[0]<250&&written!=total)return;
             last[0]=now;
             int percent=total>0?(int)Math.min(100,written*100.0/total):0;
             long speed=written*1000L/Math.max(1,now-start);
             runOnUiThread(()->{
                 if(closed)return;
                 progress.setIndeterminate(total<0);
                 progress.setProgress(percent);
                 status.setText("Menyalin "+name+" • "+formatSize(written)+" • "+formatSize(speed)+"/s");
             });
         })){source.copy(out);}
         runOnUiThread(()->{if(!closed){progress.setIndeterminate(true);status.setText("Memverifikasi SHA-256 • "+name);}});
         return destination.publish();
     }
 }

 String mimeFor(String name){
     int dot=name.lastIndexOf('.');
     if(dot<0)return "application/octet-stream";
     String ext=name.substring(dot+1).toLowerCase(Locale.ROOT);
     String mime=android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
     if(mime!=null)return mime;
     if(ext.equals("mkv"))return "video/x-matroska";
     if(ext.equals("avi"))return "video/x-msvideo";
     if(ext.equals("mov"))return "video/quicktime";
     if(ext.equals("3g2"))return "video/3gpp2";
     return "application/octet-stream";
 }

 void export(FatFiles.Entry entry){
     if(busy||files==null||device==null)return;
     task(()->{
         copyToDownloads(entry,"Download/IING STD Memory Reader");
         runOnUiThread(()->{if(!closed)status.setText("1 file terverifikasi SHA-256 • Download/IING STD Memory Reader");});
     });
 }
 void closeDiskAsync(){
     UsbDisk previous=disk;
     disk=null;
     if(previous!=null)new Thread(previous::close,"Release card reader").start();
 }
 protected void onDestroy(){closed=true;if(mediaDialog!=null)mediaDialog.dismiss();thumbnailWorker.shutdownNow();unregisterReceiver(receiver);if(busy&&worker!=null)worker.interrupt();else closeDiskAsync();super.onDestroy();}
}
