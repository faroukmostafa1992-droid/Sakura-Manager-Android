package com.sakura.manager;

import android.app.Activity;
import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.BluetoothSocket;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.util.UUID;
import java.util.ArrayList;
import java.util.List;
import android.content.ContentValues;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.content.Intent;
import android.content.ClipData;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.OutputStream;
import android.util.Base64;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_PICKER = 4102;
    private static final int BT_PERMISSION = 4103;
    private BluetoothGatt printerGatt;
    private BluetoothSocket printerSocket;
    private OutputStream printerSocketOut;
    private volatile boolean printerSppPaused=false;
    private final UUID printerSppUuid=UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private BluetoothDevice printerDevice;
    private int printerRetryCount=0;
    private static final String TARGET_PRINTER_MAC="17:1D:FD:71:AA:AA";
    private static final String TARGET_PRINTER_NAME="SC03h-1D17";
    private boolean bondReceiverRegistered=false;
    private final BroadcastReceiver printerBondReceiver=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(!BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(intent.getAction())) return;
            BluetoothDevice device=intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if(device==null || printerDevice==null || !device.getAddress().equals(printerDevice.getAddress())) return;
            int state=intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE,BluetoothDevice.ERROR);
            if(state==BluetoothDevice.BOND_BONDED){
                printerStatus("تم اقتران الطابعة بنجاح، جاري الاتصال بها...",false);
                new Handler(Looper.getMainLooper()).postDelayed(()->connectGattAfterPair(device),700);
            } else if(state==BluetoothDevice.BOND_NONE){
                printerConnecting=false;
                printerStatus("لم يكتمل اقتران الطابعة. وافق على طلب Pair من الهاتف ثم أعد المحاولة.",false);
            }
        }
    };
    private BluetoothGattCharacteristic printerWrite;
    private volatile boolean printerReady=false;
    private volatile boolean printerConnecting=false;
    private volatile byte[] pendingPrinterData=null;
    private final Object btLock=new Object();
    private final UUID printerServiceUuid=UUID.fromString("0000ae30-0000-1000-8000-00805f9b34fb");
    private final UUID printerAdvertisedServiceUuid=UUID.fromString("0000af30-0000-1000-8000-00805f9b34fb");
    private final UUID printerWriteUuid=UUID.fromString("0000ae01-0000-1000-8000-00805f9b34fb");
    private final UUID printerNotifyUuid=UUID.fromString("0000ae02-0000-1000-8000-00805f9b34fb");
    private final List<BluetoothGattDescriptor> printerNotifyDescriptors=new ArrayList<>();
    private int printerNotifyIndex=0;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        IntentFilter bondFilter=new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if(Build.VERSION.SDK_INT>=33) registerReceiver(printerBondReceiver,bondFilter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(printerBondReceiver,bondFilter);
        bondReceiverRegistered=true;
        webView = new WebView(this);
        setContentView(webView);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        webView.addJavascriptInterface(new SakuraBridge(), "SakuraAndroid");
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleExternalUrl(url);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                return handleExternalUrl(request.getUrl().toString());
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/json", "application/octet-stream"});
                startActivityForResult(intent, FILE_PICKER);
                return true;
            }
        });
        webView.loadUrl("file:///android_asset/index.html");
    }

    private boolean handleExternalUrl(String url) {
        if (url == null) return false;
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (scheme == null) return false;

        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                || "file".equalsIgnoreCase(scheme) || "about".equalsIgnoreCase(scheme)) {
            return false;
        }

        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return true;
        } catch (Exception ignored) {
            if ("whatsapp".equalsIgnoreCase(scheme) && "send".equalsIgnoreCase(uri.getHost())) {
                String phone = uri.getQueryParameter("phone");
                String message = uri.getQueryParameter("text");
                if (phone != null && !phone.trim().isEmpty()) {
                    Uri fallback = Uri.parse("https://wa.me/" + phone.replaceAll("[^0-9]", "")
                            + "?text=" + Uri.encode(message == null ? "" : message));
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, fallback));
                        return true;
                    } catch (Exception ignoredAgain) {
                        Toast.makeText(this, "تعذر فتح واتساب. تأكد من تثبيت WhatsApp أو WhatsApp Business.", Toast.LENGTH_LONG).show();
                        return true;
                    }
                }
            }
            Toast.makeText(this, "لا يوجد تطبيق لفتح هذا الرابط.", Toast.LENGTH_LONG).show();
            return true;
        }
    }


    private void printerStatus(String message, boolean ready) {
        printerReady=ready;
        String js="window.onNativePrinterStatus && window.onNativePrinterStatus("+org.json.JSONObject.quote(message)+","+ready+");";
        runOnUiThread(() -> { if(webView!=null) webView.evaluateJavascript(js,null); Toast.makeText(this,message,Toast.LENGTH_SHORT).show(); });
    }

    private boolean hasBluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= 31) return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)==PackageManager.PERMISSION_GRANTED && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)==PackageManager.PERMISSION_GRANTED;
        return Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED;
    }

    private void closePrinterGatt(BluetoothGatt gatt) {
        if(gatt!=null){try{gatt.disconnect();}catch(Exception ignored){}try{gatt.close();}catch(Exception ignored){}}
    }

    private void connectPrinterDevice(BluetoothDevice device,int mode) {
        try {
            printerDevice=device;
            printerRetryCount=mode;
            printerConnecting=true; printerReady=false;
            try{if(printerSocket!=null)printerSocket.close();}catch(Exception ignored){}
            printerSocket=null;printerSocketOut=null;
            if(printerGatt!=null) closePrinterGatt(printerGatt);
            printerGatt=null; printerWrite=null;
            int bondState=device.getBondState();
            if(bondState!=BluetoothDevice.BOND_BONDED){
                printerStatus("جاري اقتران الطابعة أولاً. وافق على طلب Pair إذا ظهر على الهاتف...",false);
                if(bondState==BluetoothDevice.BOND_BONDING) return;
                boolean started=device.createBond();
                if(!started){
                    printerConnecting=false;
                    printerStatus("تعذر بدء اقتران الطابعة. افتح إعدادات Bluetooth واعمل Pair ثم أعد المحاولة.",false);
                }
                return;
            }
            connectGattAfterPair(device);
        } catch(SecurityException e) {
            printerConnecting=false;
            printerStatus("اسمح للتطبيق بصلاحية Bluetooth والاقتران ثم أعد المحاولة",false);
        } catch(Exception e) {
            printerConnecting=false;
            printerStatus("تعذر اقتران/اتصال الطابعة: "+e.getMessage(),false);
        }
    }

    private void connectGattAfterPair(BluetoothDevice device) {
        try {
            if(device.getBondState()!=BluetoothDevice.BOND_BONDED){
                printerStatus("في انتظار اكتمال Pair مع الطابعة...",false);return;
            }
            if(printerGatt!=null) closePrinterGatt(printerGatt);
            printerGatt=null;printerWrite=null;printerReady=false;printerConnecting=true;
            printerStatus("تم الاقتران. جاري الاتصال بخدمة الطباعة...",false);
            printerGatt=device.connectGatt(this,false,gattCallback,BluetoothDevice.TRANSPORT_LE);
        } catch(Exception e){
            printerConnecting=false;
            printerStatus("تم الاقتران لكن فشل بدء الاتصال: "+e.getMessage(),false);
        }
    }

    @Override protected void onDestroy(){
        if(bondReceiverRegistered){try{unregisterReceiver(printerBondReceiver);}catch(Exception ignored){}bondReceiverRegistered=false;}
        if(printerGatt!=null){closePrinterGatt(printerGatt);printerGatt=null;}
        try{if(printerSocket!=null)printerSocket.close();}catch(Exception ignored){}
        printerSocket=null;printerSocketOut=null;
        super.onDestroy();
    }

    private void startPrinterScan() {
        try {
            BluetoothManager manager=(BluetoothManager)getSystemService(BLUETOOTH_SERVICE);
            BluetoothAdapter adapter=manager==null?null:manager.getAdapter();
            if(adapter==null || !adapter.isEnabled()){printerStatus("فعّل Bluetooth من إعدادات الهاتف أولاً",false);return;}
            // Always discover the printer's current BLE advertisement before connecting.
            // A bonded entry alone may be stale and is not proof that the printer is advertising/connectable.
            BluetoothLeScanner scanner=adapter.getBluetoothLeScanner();
            if(scanner==null){printerStatus("تعذر بدء البحث عن الطابعة",false);return;}
            printerStatus("جاري البحث عن الطابعة المقترنة SC03h-1D17 ("+TARGET_PRINTER_MAC+") عبر Bluetooth...",false);
            final boolean[] found={false};
            final ScanCallback callback=new ScanCallback(){
                @Override public void onScanResult(int type, ScanResult result){
                    BluetoothDevice device=result.getDevice();
                    String name=null;
                    try{name=result.getScanRecord()!=null?result.getScanRecord().getDeviceName():null;}catch(Exception ignored){}
                    try{if(name==null || name.trim().isEmpty())name=device.getName();}catch(SecurityException ignored){}
                    boolean hasIprintService=false;
                    try{
                        if(result.getScanRecord()!=null && result.getScanRecord().getServiceUuids()!=null){
                            for(android.os.ParcelUuid u:result.getScanRecord().getServiceUuids()){
                                if(printerServiceUuid.equals(u.getUuid()) || printerAdvertisedServiceUuid.equals(u.getUuid())){hasIprintService=true;break;}
                            }
                        }
                    }catch(Exception ignored){}
                    String normalized=name==null?"":name.toLowerCase(java.util.Locale.ROOT);
                    boolean knownName=normalized.contains("sc03h") || normalized.startsWith("sc03h-") ||
                        normalized.startsWith("iprint") || normalized.startsWith("cat") ||
                        normalized.startsWith("fc02") || normalized.startsWith("d1") ||
                        normalized.startsWith("gb01") || normalized.startsWith("gb02") ||
                        normalized.startsWith("walkprint") || normalized.startsWith("funprint");
                    if((knownName || hasIprintService) && !found[0]){
                        found[0]=true; try{scanner.stopScan(this);}catch(Exception ignored){}
                        // IMPORTANT: connect to the BLE scan result itself. Android's bonded
                        // Classic address may differ from the printer's BLE private/random address.
                        final BluetoothDevice targetDevice=device;
                        final String deviceName=(name==null || name.trim().isEmpty())?"SC03h BLE":name;
                        runOnUiThread(()->{ printerStatus("تم العثور على بث الطابعة "+deviceName+"؛ جاري الاتصال بنفس عنوان BLE المكتشف...",false); connectPrinterDevice(targetDevice,0); });
                    }
                }
                @Override public void onScanFailed(int error){printerStatus("فشل البحث عن الطابعة ("+error+")",false);}
            };
            ScanSettings scanSettings=new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            scanner.startScan(null,scanSettings,callback);
            new Handler(Looper.getMainLooper()).postDelayed(()->{
                if(!found[0]){
                    try{scanner.stopScan(callback);}catch(Exception ignored){}
                    // Fallback: the printer may be paired in Android but not expose its name in BLE advertisements.
                    try{
                        BluetoothManager bm=(BluetoothManager)getSystemService(BLUETOOTH_SERVICE);
                        BluetoothAdapter ba=bm==null?null:bm.getAdapter();
                        BluetoothDevice pairedPrinter=null;
                        if(ba!=null){
                            for(BluetoothDevice bonded:ba.getBondedDevices()){
                                String bondedName=bonded.getName();
                                if(TARGET_PRINTER_MAC.equalsIgnoreCase(bonded.getAddress())){
                                    pairedPrinter=bonded;break;
                                }
                                if(pairedPrinter==null && bondedName!=null && bondedName.equalsIgnoreCase(TARGET_PRINTER_NAME)){
                                    pairedPrinter=bonded;
                                }
                            }
                        }
                        if(pairedPrinter!=null){
                            final BluetoothDevice fallbackDevice=pairedPrinter;
                            printerStatus("لم يظهر اسم الطابعة في بث BLE، لكن وجدناها ضمن الأجهزة المقترنة ("+fallbackDevice.getName()+"). جاري تجربة الاتصال...",false);
                            connectPrinterDevice(fallbackDevice,0);
                        } else {
                            printerStatus("لم نجد الطابعة في بحث BLE أو ضمن الأجهزة المقترنة. تأكد من تشغيلها وإغلاق تطبيق iPrint ثم أعد المحاولة.",false);
                        }
                    }catch(SecurityException e){
                        printerStatus("اسمح للتطبيق بصلاحية الأجهزة القريبة للوصول إلى الطابعة المقترنة.",false);
                    }catch(Exception e){
                        printerStatus("تعذر العثور على الطابعة المقترنة: "+e.getMessage(),false);
                    }
                }
            },12000);
        } catch(SecurityException e){printerStatus("اسمح للتطبيق بصلاحية Bluetooth ثم أعد المحاولة",false);}
        catch(Exception e){printerStatus("تعذر البحث عن الطابعة: "+e.getMessage(),false);}
    }

    private final BluetoothGattCallback gattCallback=new BluetoothGattCallback(){
        @Override public void onConnectionStateChange(BluetoothGatt gatt,int status,int newState){
            if(status==BluetoothGatt.GATT_SUCCESS && newState==BluetoothProfile.STATE_CONNECTED){printerStatus("تم الاتصال بالطابعة، جاري تجهيز الطباعة...",false);gatt.discoverServices();}
            else if(newState==BluetoothProfile.STATE_DISCONNECTED){
                if(printerSocket!=null && printerSocket.isConnected()){
                    try{gatt.close();}catch(Exception ignored){}
                    return;
                }
                printerReady=false; printerWrite=null;
                if((status==133 || status==147) && printerRetryCount==0){
                    printerConnecting=false;
                    printerRetryCount=1;
                    printerStatus("انتهت محاولة الاتصال المباشر (رمز "+status+")، جاري البحث عن بث الطابعة BLE ثم إعادة الاتصال...",false);
                    try{gatt.close();}catch(Exception ignored){}
                    printerGatt=null; printerDevice=null;
                    new Handler(Looper.getMainLooper()).postDelayed(()->startPrinterScan(),900);
                } else {
                    printerConnecting=false;
                    if(printerGatt==gatt) printerGatt=null;
                    printerStatus("فشل اتصال Bluetooth بالطابعة (رمز "+status+"). أعد تشغيل الطابعة وأعد المحاولة.",false);
                    try{gatt.close();}catch(Exception ignored){}
                }
            }
        }
        @Override public void onServicesDiscovered(BluetoothGatt gatt,int status){
            if(status!=BluetoothGatt.GATT_SUCCESS){printerConnecting=false;printerStatus("تعذر قراءة خدمات الطابعة (رمز "+status+")",false);return;}
            BluetoothGattCharacteristic selectedWrite=null;
            int bestRank=99;
            printerNotifyDescriptors.clear();
            for(android.bluetooth.BluetoothGattService service:gatt.getServices()){
                for(BluetoothGattCharacteristic ch:service.getCharacteristics()){
                    String uuid=ch.getUuid().toString().toLowerCase(java.util.Locale.ROOT);
                    int rank=uuid.endsWith("ae01")?0:uuid.endsWith("ae3b")?1:uuid.endsWith("ae10")?2:uuid.endsWith("ffe1")?3:uuid.endsWith("ff01")?4:uuid.endsWith("ff02")?5:99;
                    boolean writable=(ch.getProperties() & (BluetoothGattCharacteristic.PROPERTY_WRITE|BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE))!=0;
                    if(writable && rank<bestRank){selectedWrite=ch;bestRank=rank;}
                    boolean notifiable=(ch.getProperties() & (BluetoothGattCharacteristic.PROPERTY_NOTIFY|BluetoothGattCharacteristic.PROPERTY_INDICATE))!=0;
                    if(notifiable){
                        try{gatt.setCharacteristicNotification(ch,true);}catch(Exception ignored){}
                        BluetoothGattDescriptor cccd=ch.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"));
                        if(cccd!=null)printerNotifyDescriptors.add(cccd);
                    }
                }
            }
            if(selectedWrite==null){
                StringBuilder diag=new StringBuilder("BLE لا يعرض منفذ كتابة؛ الخدمات: ");
                for(android.bluetooth.BluetoothGattService svc:gatt.getServices()){
                    diag.append(svc.getUuid().toString()).append(" [");
                    for(BluetoothGattCharacteristic ch:svc.getCharacteristics()){
                        diag.append(ch.getUuid().toString()).append(":").append(ch.getProperties()).append(", ");
                    }
                    diag.append("] ");
                }
                String details=diag.toString();
                if(details.length()>420) details=details.substring(0,420);
                printerStatus(details+" — جاري التحويل إلى Bluetooth Classic SPP...",false);
                try{gatt.disconnect();gatt.close();}catch(Exception ignored){}
                if(printerGatt==gatt)printerGatt=null;
                startClassicPrinterConnection();
                return;
            }
            if(printerNotifyDescriptors.isEmpty()){
                printerStatus("BLE لا يعرض قناة إشعارات مناسبة؛ جاري تجربة منفذ Bluetooth Classic SPP...",false);
                try{gatt.disconnect();gatt.close();}catch(Exception ignored){}
                if(printerGatt==gatt)printerGatt=null;
                startClassicPrinterConnection();
                return;
            }
            printerWrite=selectedWrite;
            printerGatt=gatt;
            printerNotifyIndex=0;
            printerStatus("تم العثور على قناة الطباعة؛ جاري تفعيل إشعارات الطابعة...",false);
            writeNextPrinterNotification(gatt);
        }
        @Override public void onDescriptorWrite(BluetoothGatt gatt,BluetoothGattDescriptor descriptor,int status){
            if(status!=BluetoothGatt.GATT_SUCCESS){
                printerConnecting=false;printerReady=false;
                printerStatus("فشل تفعيل إشعارات الطابعة (رمز "+status+")",false);
                return;
            }
            printerNotifyIndex++;
            writeNextPrinterNotification(gatt);
        }
        private void writeNextPrinterNotification(BluetoothGatt gatt){
            if(printerNotifyIndex>=printerNotifyDescriptors.size()){
                printerConnecting=false;printerReady=true;printerGatt=gatt;
                printerStatus("تم الاتصال بالطابعة وتفعيل قناة الطباعة",true);
                byte[] queued=pendingPrinterData;pendingPrinterData=null;
                if(queued!=null)sendPrinterBytes(queued);
                return;
            }
            BluetoothGattDescriptor d=printerNotifyDescriptors.get(printerNotifyIndex);
            BluetoothGattCharacteristic ch=d.getCharacteristic();
            byte[] value=(ch.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY)!=0
                ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
            boolean started;
            if(Build.VERSION.SDK_INT>=33) started=gatt.writeDescriptor(d,value)==BluetoothGatt.GATT_SUCCESS;
            else {d.setValue(value);started=gatt.writeDescriptor(d);}
            if(!started){
                printerConnecting=false;printerReady=false;
                printerStatus("تعذر تفعيل إشعارات الطابعة؛ أعد الاتصال",false);
            }
        }
        @Override public void onCharacteristicWrite(BluetoothGatt gatt,BluetoothGattCharacteristic characteristic,int status){synchronized(btLock){btLock.notifyAll();}}
    };

    private void startSppReader(BluetoothSocket socket){
        new Thread(()->{
            byte[] carry=new byte[2048];int used=0;byte[] incoming=new byte[512];
            try{
                java.io.InputStream in=socket.getInputStream();
                while(socket.isConnected()){
                    int n=in.read(incoming);if(n<0)break;
                    if(n==0)continue;
                    int copy=Math.min(n,carry.length-used);
                    if(copy<=0){used=0;copy=Math.min(n,carry.length);}
                    System.arraycopy(incoming,0,carry,used,copy);used+=copy;
                    int at=0;
                    while(at+8<=used){
                        if((carry[at]&255)==0x51 && (carry[at+1]&255)==0x78){
                            int len=(carry[at+4]&255)|((carry[at+5]&255)<<8);
                            int frameLen=8+len;if(at+frameLen>used)break;
                            if((carry[at+2]&255)==0xAE && len>0)printerSppPaused=(carry[at+6]&255)==0x10;
                            at+=frameLen;
                        }else at++;
                    }
                    if(at>0){System.arraycopy(carry,at,carry,0,used-at);used-=at;}
                }
            }catch(Exception ignored){printerSppPaused=false;}
        },"Sakura-SPP-Reader").start();
    }

    private void startClassicPrinterConnection(){
        printerConnecting=true;printerReady=false;
        new Thread(()->{
            BluetoothSocket socket=null;
            try{
                BluetoothManager manager=(BluetoothManager)getSystemService(BLUETOOTH_SERVICE);
                BluetoothAdapter adapter=manager==null?null:manager.getAdapter();
                if(adapter==null || !adapter.isEnabled())throw new Exception("Bluetooth غير مفعل");
                BluetoothDevice target=null;
                for(BluetoothDevice bonded:adapter.getBondedDevices()){
                    if(TARGET_PRINTER_MAC.equalsIgnoreCase(bonded.getAddress())){target=bonded;break;}
                }
                if(target==null)throw new Exception("لم أجد SC03h-1D17 ضمن الأجهزة المقترنة. اعمل Pair من إعدادات الهاتف أولاً.");
                printerDevice=target;
                adapter.cancelDiscovery();
                printerStatus("جاري فتح منفذ Bluetooth Classic SPP للطابعة "+TARGET_PRINTER_NAME+"...",false);
                try{
                    socket=target.createRfcommSocketToServiceRecord(printerSppUuid);
                    socket.connect();
                }catch(Exception secureError){
                    try{if(socket!=null)socket.close();}catch(Exception ignored){}
                    socket=target.createInsecureRfcommSocketToServiceRecord(printerSppUuid);
                    socket.connect();
                }
                printerSocket=socket;
                printerSocketOut=socket.getOutputStream();
                printerSppPaused=false;
                startSppReader(socket);
                printerGatt=null;printerWrite=null;
                printerConnecting=false;printerReady=true;
                printerStatus("تم الاتصال بالطابعة عبر Bluetooth Classic SPP — منفذ الكتابة جاهز",true);
                byte[] queued=pendingPrinterData;pendingPrinterData=null;
                if(queued!=null)sendPrinterBytes(queued);
            }catch(Exception e){
                try{if(socket!=null)socket.close();}catch(Exception ignored){}
                printerSocket=null;printerSocketOut=null;printerConnecting=false;printerReady=false;
                printerStatus("فشل فتح منفذ SPP للطابعة: "+e.getMessage(),false);
            }
        },"Sakura-Printer-SPP").start();
    }

    private void sendPrinterBytes(byte[] data) {
        new Thread(() -> {
            try {
                if(!printerReady) throw new Exception("الاتصال بالطابعة غير جاهز");
                if(printerSocket!=null && printerSocket.isConnected() && printerSocketOut!=null){
                    for(int offset=0;offset<data.length;offset+=180){
                        int end=Math.min(offset+180,data.length);
                        byte[] chunk=java.util.Arrays.copyOfRange(data,offset,end);
                        long waitUntil=System.currentTimeMillis()+10000;
                        while(printerSppPaused && System.currentTimeMillis()<waitUntil)Thread.sleep(20);
                        if(printerSppPaused)throw new Exception("الطابعة أوقفت استقبال البيانات (Buffer full)");
                        printerSocketOut.write(chunk);printerSocketOut.flush();
                        Thread.sleep(4);
                    }
                    printerStatus("تم إرسال الفاتورة عبر Bluetooth Classic إلى الطابعة",true);
                    return;
                }
                if(printerGatt==null || printerWrite==null) throw new Exception("لا يوجد اتصال BLE أو منفذ SPP جاهز");
                for(int offset=0;offset<data.length;offset+=180){
                    int end=Math.min(offset+180,data.length);
                    byte[] chunk=java.util.Arrays.copyOfRange(data,offset,end);
                    synchronized(btLock){
                        boolean started;
                        if(Build.VERSION.SDK_INT>=33) started=printerGatt.writeCharacteristic(printerWrite,chunk,BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)==BluetoothGatt.GATT_SUCCESS;
                        else {printerWrite.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);printerWrite.setValue(chunk);started=printerGatt.writeCharacteristic(printerWrite);}
                        if(!started) throw new Exception("تعذر إرسال جزء من الفاتورة");
                        btLock.wait(3000);
                    }
                    Thread.sleep(10);
                }
                printerStatus("تم إرسال الفاتورة إلى الطابعة",true);
            } catch(Exception e){printerStatus("فشلت الطباعة: "+e.getMessage(),printerReady);}
        }).start();
    }
    private class SakuraBridge {

        @JavascriptInterface public void connectPrinter() {
            runOnUiThread(() -> {
                if(!hasBluetoothPermissions()){
                    if(Build.VERSION.SDK_INT>=31) requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT},BT_PERMISSION);
                    else if(Build.VERSION.SDK_INT>=23) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION},BT_PERMISSION);
                    return;
                }
                startPrinterScan();
            });
        }

        @JavascriptInterface public void printPrinterData(String base64) {
            try {
                final byte[] data=Base64.decode(base64,Base64.DEFAULT);
                runOnUiThread(()->{
                    try{
                        if(printerSocket!=null && printerSocket.isConnected() && printerSocketOut!=null){
                            sendPrinterBytes(data);return;
                        }
                        if(printerReady && printerGatt!=null && printerWrite!=null){
                            sendPrinterBytes(data);return;
                        }
                        // Queue the print job and connect automatically on the paired Classic SPP channel.
                        pendingPrinterData=data;
                        if(printerConnecting){
                            printerStatus("جاري الاتصال بالطابعة؛ ستتم الطباعة تلقائيًا فور جاهزيتها...",false);return;
                        }
                        if(!hasBluetoothPermissions()){
                            if(Build.VERSION.SDK_INT>=31) requestPermissions(new String[]{Manifest.permission.BLUETOOTH_SCAN,Manifest.permission.BLUETOOTH_CONNECT},BT_PERMISSION);
                            else if(Build.VERSION.SDK_INT>=23) requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION},BT_PERMISSION);
                            printerStatus("اسمح بصلاحيات Bluetooth مرة واحدة؛ سيكتمل الاتصال والطباعة تلقائيًا.",false);
                            return;
                        }
                        printerStatus("لمسة واحدة: جاري الاتصال بالطابعة المقترنة ثم طباعة التقرير/الفاتورة...",false);
                        startClassicPrinterConnection();
                    }catch(Exception e){pendingPrinterData=null;printerStatus("تعذر بدء الطباعة تلقائيًا: "+e.getMessage(),false);}
                });
            } catch(Exception e){printerStatus("تعذر تجهيز الفاتورة للطباعة: "+e.getMessage(),false);}
        }
        @JavascriptInterface public void shareInvoiceJpg(String base64, String caption, String fileName) {
            runOnUiThread(() -> {
                try {
                    String data = base64 == null ? "" : base64;
                    int comma = data.indexOf(',');
                    if (comma >= 0) data = data.substring(comma + 1);
                    byte[] bytes = Base64.decode(data, Base64.DEFAULT);
                    ContentValues values = new ContentValues();
                    String safeName = (fileName == null ? "Sakura-Invoice.jpg" : fileName).replaceAll("[^a-zA-Z0-9._-]", "_");
                    if (!safeName.toLowerCase().endsWith(".jpg")) safeName += ".jpg";
                    values.put(MediaStore.Images.Media.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Sakura Manager");
                    Uri imageUri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                    if (imageUri == null) throw new Exception("تعذر حفظ صورة الفاتورة");
                    try (OutputStream out = getContentResolver().openOutputStream(imageUri)) {
                        if (out == null) throw new Exception("تعذر كتابة صورة الفاتورة");
                        out.write(bytes);
                    }
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("image/jpeg");
                    send.putExtra(Intent.EXTRA_STREAM, imageUri);
                    send.putExtra(Intent.EXTRA_TEXT, caption == null ? "Sakura Cosmetics invoice" : caption);
                    // Open the fixed Sakura WhatsApp destination; the user confirms Send manually.
                    send.putExtra("jid", "201113051389@s.whatsapp.net");
                    send.putExtra(Intent.EXTRA_PHONE_NUMBER, "201113051389");
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    send.setClipData(ClipData.newUri(getContentResolver(), "Sakura invoice", imageUri));
                    boolean whatsappAvailable = false;
                    if (getPackageManager().getLaunchIntentForPackage("com.whatsapp") != null) {
                        send.setPackage("com.whatsapp");
                        whatsappAvailable = true;
                    } else if (getPackageManager().getLaunchIntentForPackage("com.whatsapp.w4b") != null) {
                        send.setPackage("com.whatsapp.w4b");
                        whatsappAvailable = true;
                    }
                    if (whatsappAvailable) {
                        try {
                            startActivity(send);
                        } catch (Exception directError) {
                            send.setPackage(null);
                            startActivity(Intent.createChooser(send, "اختار WhatsApp لإرسال صورة الفاتورة"));
                        }
                    } else {
                        startActivity(Intent.createChooser(send, "اختار WhatsApp لإرسال صورة الفاتورة"));
                    }
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر تجهيز صورة الفاتورة: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void openWhatsAppText(String url) {
            runOnUiThread(() -> {
                try {
                    if (url == null || !url.startsWith("https://wa.me/")) throw new Exception("رابط واتساب غير صالح");
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر فتح WhatsApp: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void openWhatsApp(String phone, String message) {
            runOnUiThread(() -> {
                try {
                    String digits = phone == null ? "" : phone.replaceAll("[^0-9]", "");
                    if (digits.startsWith("0")) digits = "20" + digits.substring(1);
                    if (digits.isEmpty()) throw new Exception("رقم واتساب غير صحيح");
                    Uri uri = Uri.parse("https://api.whatsapp.com/send?phone=" + digits + "&text=" + Uri.encode(message == null ? "" : message));
                    Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                    startActivity(intent);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر فتح واتساب: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void saveBase64File(String fileName, String base64, String mimeType) {
            runOnUiThread(() -> {
                try {
                    String safeName = (fileName == null ? "sakura-report.xlsx" : fileName).replaceAll("[^a-zA-Z0-9._-]", "_");
                    if (!safeName.toLowerCase().endsWith(".xlsx")) safeName += ".xlsx";
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, mimeType == null ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" : mimeType);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Sakura Manager");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new Exception("تعذر إنشاء الملف");
                    byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new Exception("تعذر فتح الملف");
                        out.write(bytes);
                    }
                    Toast.makeText(MainActivity.this, "تم حفظ ملف Excel في Downloads/Sakura Manager", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "فشل حفظ Excel: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void saveJson(String fileName, String json) {
            runOnUiThread(() -> {
                try {
                    String safeName = (fileName == null ? "sakura-data.json" : fileName).replaceAll("[^a-zA-Z0-9._-]", "_");
                    if (!safeName.toLowerCase().endsWith(".json")) safeName += ".json";
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Sakura Manager");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new Exception("تعذر إنشاء الملف");
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new Exception("تعذر فتح الملف");
                        out.write(json.getBytes(StandardCharsets.UTF_8));
                    }
                    Toast.makeText(MainActivity.this, "تم حفظ ملف JSON في Downloads/Sakura Manager", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "فشل حفظ JSON: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_PICKER && fileCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) results = new Uri[]{data.getData()};
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
