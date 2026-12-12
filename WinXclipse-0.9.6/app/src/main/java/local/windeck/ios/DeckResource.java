// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.io.InputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import static local.windeck.ios.MachImage.require;

/** One small data-only document, detached from the reviewed executable.
 * Scan tag sizes and exact pixel count without reconstructing any colors. */
public final class DeckResource {
    public static final int MAX_BYTES=1024,MAX_PIXELS=144;
    public final int width,height;
    public final String sha256;
    private final byte[] bytes;
    public static DeckResource readQoi(InputStream in)throws IOException {
        require(in!=null,"RESOURCE_STREAM");
        return fromQoi(DeckBundle.bounded(in,MAX_BYTES));
    }
    public static DeckResource fromQoi(byte[] input) {
        require(input!=null && input.length>=23 && input.length<=MAX_BYTES,"RESOURCE_SIZE");
        return new DeckResource(input.clone());
    }
    private DeckResource(byte[] data) {
        bytes=data;
        ByteBuffer b=ByteBuffer.wrap(bytes);
        require(b.getInt()==0x716f6966,"QOI_MAGIC");
        width=b.getInt();height=b.getInt();
        require(width>0 && width<=32 && height>0 && height<=32 && width*height<=MAX_PIXELS,"QOI_DIMENSIONS");
        require((data[12]==3 || data[12]==4) && data[13]==0,"QOI_FORMAT");
        int end=data.length-8,p=14,left=width*height;
        require(b.getLong(end)==1,"QOI_END");
        while(p<end) {
            int op=data[p++]&255;
            int tail=op==255?4:op==254?3:(op>>6)==2?1:0;
            require(p+tail<=end,"QOI_TRUNCATED");
            p+=tail;
            left-=op>=192 && op<=253?1+(op&63):1;
            require(left>=0,"QOI_OVERFLOW");
        }
        require(left==0,"QOI_LENGTH");
        sha256=DeckBundle.digest(bytes);
    }
    byte[] copy(){return bytes.clone();}
}
