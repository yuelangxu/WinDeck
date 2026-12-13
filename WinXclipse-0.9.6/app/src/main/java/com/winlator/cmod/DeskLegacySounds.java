package com.winlator.cmod;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Earlier PrepareSounds exports must not mask every theme on upgrades.
 * Recognize an exact shared-root export only. Never move, replace, or delete it.
 * A theme subfolder is always an explicit override, even for the same bytes.
 */
final class DeskLegacySounds {
    private DeskLegacySounds(){}
    static boolean exported(String key,File file){
        if(file==null||!file.getName().equals(key+".ogg"))return false;
        long size=file.length();
        switch(key){
            case "startup":
                return size==12306L&&matches(file,size,"4f0fcb088200b82c3a8fe754ee77851345303beeb34a6bc959bfd98cd194fbf7")
                        ||size==30348L&&matches(file,size,"6cc4c1f55e34adb602a2838691aaa8f4abe3ea756d90f491c707a328b79c0bad");
            case "logoff":
                return size==6793L&&matches(file,size,"c5de264dc2315ad7ee57a9a6117af4baee607432be45f1d0e0f85b7d853cbb0a")
                        ||size==13629L&&matches(file,size,"f2e3a7c65cffd54eb08602bba7c85616bb40ad4a2c26c933aa613801b578f69c");
            case "recycle":
                return size==8029L&&matches(file,size,"867d9a83d06c1afd9b7c3ab82df63288a06ff0698278c72c5d14e69457ceccc5")
                        ||size==9510L&&matches(file,size,"4f98d22e63fdffc64008f366f73d73134498769a2dbff67c4e18390e473982ec");
            case "notify":
                return size==7176L&&matches(file,size,"caf95ab2ec497193b1ffb8826e97d71f09f78c8eb7b3f53931f07ed36297c056")
                        ||size==14416L&&matches(file,size,"3529f1fa3df9c137ee96b5afa9c6d4e41b2cfe0b39c78421b6b0656c672e9a69");
            case "error":
                return size==5830L&&matches(file,size,"0697d04b987a314742207d41ce9ffcf75a715af6d41684c53bada2b3aa1cad6b")
                        ||size==11523L&&matches(file,size,"a7a21927127afda9dc1b2868c5fa1357035aa806c4778694732ac754ff117be3");
            case "menu":
                return size==5116L&&matches(file,size,"272a553b79c3ef46c5775cc3e75705659644c3985214039aaaf725f2efbdb3cc")
                        ||size==5716L&&matches(file,size,"bf6986087822606cf64672d9e40e4a1cde9109880f1e112738b0d7795fc29433");
            case "navigate":
                return size==4916L&&matches(file,size,"35557c455e2571a92fa713ffbac5ad3c96e1ef63a0a4567a5d3e6e5a56ab09a4")
                        ||size==4904L&&matches(file,size,"e442ca544177a06985b16889e139519d02e521f4b92ccb68d1774b4f25117d81");
            default:return false;
        }
    }
    private static boolean matches(File file,long size,String expected){
        try(InputStream stream=Files.newInputStream(file.toPath(),LinkOption.NOFOLLOW_LINKS)){
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            byte[] data=new byte[8192];
            long total=0;
            for(int count;(count=stream.read(data))!=-1;){
                if(count==0||(total+=count)>size)return false;
                digest.update(data,0,count);
            }
            if(total!=size)return false;
            byte[] actual=digest.digest();
            for(int i=0;i<actual.length;i++){
                int value=Character.digit(expected.charAt(2*i),16)*16+Character.digit(expected.charAt(2*i+1),16);
                if((actual[i]&255)!=value)return false;
            }
            return true;
        }catch(IOException|SecurityException|NoSuchAlgorithmException e){return false;}
    }
}
