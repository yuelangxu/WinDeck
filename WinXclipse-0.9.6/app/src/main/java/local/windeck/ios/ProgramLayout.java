// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.util.*;
import local.windeck.ios.ProgramKit.Node;
import static local.windeck.ios.ProgramCanvas.*;
import static local.windeck.ios.MachImage.*;

/** Positive parent insets, a vertical scroll document and fixed-axis stack views.
 * Unsupported constraints are rejected when the guest installs them. */
final class ProgramLayout {
    private final IdentityHashMap<Node,List<String>> lines=new IdentityHashMap<>();
    List<String> rows(Node n){return lines.get(n);}
    int arrange(Node n,int w){
        require(w>0&&w<=ProgramProfile.WIDTH,"LAYOUT_WIDTH");
        n.w=w;
        switch(n.kind){
            case "UIView":case "UIScrollView":{
                require(n.children.size()==1,"PIN_COUNT");
                Node v=n.children.get(0);
                v.x=v.left;v.y=v.top;
                n.h=v.top+arrange(v,w-v.left-v.right)+v.bottom;break;
            }
            case "UIStackView":{
                require(n.distribution==0||n.distribution==1,"STACK_DISTRIBUTION");
                require(n.alignment==0||n.alignment==3,"STACK_ALIGNMENT");
                if(n.axis==1){
                    require(n.distribution==0&&n.alignment==0,"COLUMN_MODE");
                    n.h=0;
                    for(Node v:n.children){
                        if(n.h>0)n.h+=n.spacing;
                        v.x=0;v.y=n.h;n.h+=arrange(v,w);
                    }
                }else{
                    require(n.axis==0,"STACK_AXIS");row(n);
                }
                break;
            }
            case "UIButton":n.h=Math.max(40,height(n.font.size)+2*n.paddingY);break;
            case "UILabel":{
                List<String> rows=wrap(n.text,n.font.size,n.font.bold,w,n.lines);
                lines.put(n,rows);n.h=height(n.font.size)*rows.size();break;
            }
            case "UIStepper":case "UISegmentedControl":n.h=38;break;
            case "UIProgressView":n.h=Math.max(4,n.thickness);break;
            default:throw fault("LAYOUT_NODE");
        }
        require(n.h>=1&&n.h<=4096,"LAYOUT_HEIGHT");
        return n.h;
    }
    private void row(Node n){
        int count=n.children.size();
        require(count>0,"EMPTY_ROW");
        int rest=n.w-(count-1)*n.spacing;
        // Fill uses intrinsic trailing control widths. The leading label is flexible.
        for(int i=count-1;i>=0;i--){
            Node v=n.children.get(i);
            int width;
            if(i==0)width=rest;
            else if(n.distribution==1)width=rest/(i+1);
            else if(v.is("UIStepper"))width=106;
            else if(v.is("UILabel"))width=width(v.text,v.font.size,v.font.bold)+2;
            else throw fault("ROW_MODE");
            rest-=width;
            v.x=rest+i*n.spacing;
            arrange(v,width);
        }
        n.h=0;
        for(Node v:n.children)n.h=Math.max(n.h,v.h);
        for(Node v:n.children){
            if(n.alignment==0){v.y=0;v.h=n.h;}
            else v.y=(n.h-v.h)/2;
        }
    }
}
