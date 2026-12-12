// SPDX-License-Identifier: MIT
package local.windeck.ios;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import static local.windeck.ios.MachImage.require;

/** Immutable policy provisioned by the trusted host. Neither parameter may come from a guest. */
public final class DeckCatalog {
    public static final DeckCatalog EMPTY=new DeckCatalog();
    public static final int MAX_BYTES=8192;
    private final Set<String> pairs=new HashSet<>(),metadata=new HashSet<>(),programs=new HashSet<>();
    private DeckCatalog() {}
    /** Both inputs are trusted release configuration. Pin the asset SHA-256 separately in host code. */
    public static DeckCatalog fromHostAsset(byte[] asset,String pinnedSha256) {
        require(asset!=null && asset.length>0 && asset.length<=MAX_BYTES,"CATALOG_SIZE");
        byte[] bytes=asset.clone();
        require(DeckBundle.digest(bytes).equals(pinnedSha256),"CATALOG_PIN");
        String[] lines=new String(bytes,StandardCharsets.US_ASCII).split("\n",-1);
        require(lines.length>=3 && lines.length<=64 && lines[0].equals("WINDECK-IOS-REVIEW-1")
            && lines[lines.length-1].isEmpty(),"CATALOG_HEADER");
        DeckCatalog c=new DeckCatalog();
        for(int i=1;i<lines.length-1;i++) {
            String pair=lines[i];
            require(pair.matches("[0-9a-f]{64} [0-9a-f]{64}") && c.pairs.add(pair),"CATALOG_PAIR");
            c.metadata.add(pair.substring(0,64));c.programs.add(pair.substring(65));
        }
        return c;
    }
    boolean reviewed(String info,String code) {
        if(pairs.contains(info+" "+code))return true;
        require(!metadata.contains(info) && !programs.contains(code),"PAIR_MISMATCH");
        return false;
    }
}
