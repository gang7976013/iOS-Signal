package io.github.aiexile.iossignal;

import android.content.pm.ApplicationInfo;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.telephony.SubscriptionManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import java.lang.reflect.Method;
import java.util.WeakHashMap;
import java.util.function.Supplier;

/** Keep both ColorOS 16 SIM views bound to SystemUI while showing one icon. */
final class SimStack {
    private final PlainMobile plain;
    private final Supplier<ApplicationInfo> module;
    private Resources resources;
    private Method subscription;
    // An ImageView can be reused for a different resource without IconViewBinder.
    // Track only known drawables; an unknown replacement must restore both slots.
    private final WeakHashMap<Drawable,Integer> levels=new WeakHashMap<>();
    volatile String lastAttempt="未进入双卡合并";
    private volatile int dataSim=-1;

    SimStack(PlainMobile plain,Supplier<ApplicationInfo> module){
        this.plain=plain;this.module=module;
    }
    void resolve(Class<?> mobile){
        try{subscription=Match.instance(mobile,false,"getSubId",int.class);}
        catch(NoSuchMethodException ignored){
            try{subscription=Match.instance(mobile,false,"getSlotTag",int.class);}
            catch(NoSuchMethodException unavailable){ModuleLog.error("双卡顺序",unavailable);}
        }
    }
    // Run on the network worker, never make telephony calls while drawing.
    boolean sample(){
        int id;
        try{id=SubscriptionManager.getActiveDataSubscriptionId();}
        catch(RuntimeException ignored){return false;}
        if(id==dataSim)return false;
        dataSim=id;
        return true;
    }
    synchronized void remember(Drawable drawable,int level){
        if(drawable!=null&&level!=-1)levels.put(drawable,level);
    }
    private synchronized int level(Drawable drawable){
        return levels.getOrDefault(drawable,-1);
    }
    void bound(ImageView image,int level){
        remember(image.getDrawable(),level);
        image.invalidate();
    }
    private Drawable load(View host,int id)throws Exception{
        if(resources==null){
            var packages=host.getContext().getPackageManager();
            try{resources=packages.getResourcesForApplication(module.get());}
            catch(Exception unavailable){resources=packages.getResourcesForApplication(Protocol.APP);}
        }
        return resources.getDrawable(id,null).mutate();
    }
    private boolean dataOnRight(PlainMobile.Row left,PlainMobile.Row right){
        int data=dataSim;
        if(data>=0&&subscription!=null)try{
            if((int)subscription.invoke(right.host)==data)return true;
            if((int)subscription.invoke(left.host)==data)return false;
        }catch(ReflectiveOperationException ignored){subscription=null;}
        return right.hasNetwork()&&!left.hasNetwork();
    }
    private static boolean ready(PlainMobile.Row row){
        return row!=null&&row.group.isAttachedToWindow()&&row.signal.getVisibility()==View.VISIBLE
            &&row.signal.getDrawable()!=null&&row.signal.getWidth()>0;
    }
    final class Pair {
        private PlainMobile.Row primary,secondary;
        private Drawable original,combined;
        private int top,bottom;
        boolean pairedSlot(View child){
            return primary!=null&&(child==primary.host||child==secondary.host)
                &&child.getVisibility()==View.VISIBLE&&child.getWidth()>0;
        }
        private int current(PlainMobile.Row row){
            Drawable drawable=row.signal.getDrawable();
            return level(row==primary&&drawable==combined?original:drawable);
        }
        void clear(){
            if(primary==null)return;
            if(primary.signal.getDrawable()==combined)primary.signal.setImageDrawable(original);
            secondary.secondary(false);
            primary=secondary=null;
            original=combined=null;
        }
        ViewGroup apply(ViewGroup left,ViewGroup right)throws Exception{
            PlainMobile.Row a=plain.attach(left),b=plain.attach(right);
            if(Protection.Feature.PLAIN.paused()||!ready(a)||!ready(b)){
                lastAttempt="单排保护或控件未就绪";
                clear();return null;
            }
            boolean reverse=dataOnRight(a,b);
            PlainMobile.Row first=reverse?b:a,second=reverse?a:b;
            int upper=current(first),lower=current(second);
            // An unknown resource may be a carrier-specific icon. Never hide it.
            if(upper==-1||lower==-1){
                lastAttempt=upper==-1?(lower==-1?"两卡图标未知":"上排图标未知"):"下排图标未知";
                clear();return null;
            }
            if(first!=primary||second!=secondary)clear();
            ImageView image=first.signal;
            if(primary==null||image.getDrawable()!=combined||upper!=top||lower!=bottom){
                Drawable bars=load(image,upper<0?R.drawable.stat_signal_lte_signal_stacked_primary_noservice:
                    SignalIcons.TOP[upper]);
                Drawable dots=load(image,SignalIcons.BOTTOM[Math.max(0,lower)]);
                if(image.getDrawable()!=combined)original=image.getDrawable();
                combined=new LayerDrawable(new Drawable[]{bars,dots});
                primary=first;secondary=second;top=upper;bottom=lower;
                image.setImageDrawable(combined);
                ModuleLog.event("双卡堆叠","上="+top+" 下="+bottom);
            }
            // ImageView reapplies its own tint and color filter to the layer.
            secondary.secondary(true);
            lastAttempt="已合并";
            return primary.host;
        }
    }
}
