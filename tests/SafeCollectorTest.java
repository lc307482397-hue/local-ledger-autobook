package org.localledger.module;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class SafeCollectorTest {
    static final class N implements SafeCollector.Node {
        String owner="com.eg.android.AlipayGphone", text="", desc="";
        boolean sens, pass, vis=true, edit; int reads, closed;
        final List<N> children=new ArrayList<N>();
        N add(N n){children.add(n);return this;}
        public boolean sensitive(){return sens;} public boolean password(){return pass;}
        public boolean visible(){return vis;} public boolean editable(){return edit;}
        public String owner(){return owner;} public String text(){reads++;return text;}
        public String description(){reads++;return desc;} public int children(){return children.size();}
        public SafeCollector.Node child(int i){return children.get(i);} public void close(){closed++;}
    }
    static void ok(boolean b,String m){if(!b)throw new AssertionError(m);}
    public static void main(String[] args){int count=0;
        N root=new N();root.text="支付成功";N amount=new N();amount.text="¥1.00";root.add(amount);
        SafeCollector.Snapshot s=SafeCollector.collect(root,"com.eg.android.AlipayGphone");
        ok(s.safe()&&s.lines.equals(Arrays.asList("支付成功","¥1.00")),"collect basics");count+=3;
        N bad=new N();N sensitive=new N();sensitive.sens=true;sensitive.text="secret";bad.add(sensitive);
        s=SafeCollector.collect(bad,"com.eg.android.AlipayGphone");
        ok(!s.safe()&&s.lines.isEmpty()&&s.sensitive&&sensitive.reads==0&&sensitive.closed==1,"sensitive stop");count+=5;
        N passRoot=new N();passRoot.owner="com.tencent.mm";N password=new N();password.owner="com.tencent.mm";password.pass=true;password.text="hidden";passRoot.add(password);
        s=SafeCollector.collect(passRoot,"com.tencent.mm");
        ok(!s.safe()&&s.lines.isEmpty()&&s.password&&password.reads==0,"password stop");count+=4;
        N editRoot=new N();editRoot.owner="com.tencent.mm";N hiddenEdit=new N();hiddenEdit.owner="com.tencent.mm";hiddenEdit.edit=true;hiddenEdit.vis=false;hiddenEdit.text="secret";editRoot.add(hiddenEdit);
        s=SafeCollector.collect(editRoot,"com.tencent.mm");
        ok(s.safe()&&hiddenEdit.reads==0,"hidden editable skipped");count+=2;
        N input=new N();input.owner="com.tencent.mm";N visibleEdit=new N();visibleEdit.owner="com.tencent.mm";visibleEdit.edit=true;input.add(visibleEdit);
        s=SafeCollector.collect(input,"com.tencent.mm");
        ok(s.safe()&&s.input&&s.lines.isEmpty()&&visibleEdit.reads==0,"visible input skipped");count+=4;
        N foreignRoot=new N();N foreign=new N();foreign.owner="com.other.app";foreign.text="leak";foreignRoot.add(foreign);
        s=SafeCollector.collect(foreignRoot,"com.eg.android.AlipayGphone");
        ok(!s.safe()&&s.foreign&&s.lines.isEmpty()&&foreign.reads==0,"foreign fail closed");count+=4;
        try{SafeCollector.collect(new N(),"com.other.app");throw new AssertionError("package accepted");}
        catch(IllegalArgumentException expected){count++;}
        N limited=new N();limited.owner="com.tencent.mm";limited.text=new String(new char[513]).replace('\0','x');
        s=SafeCollector.collect(limited,"com.tencent.mm");ok(!s.safe()&&s.limited&&s.lines.isEmpty(),"length limit");count+=3;
        System.out.println("SafeCollector assertions: "+count);
    }
}
