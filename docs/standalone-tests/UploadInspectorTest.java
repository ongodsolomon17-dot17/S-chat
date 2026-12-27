package com.stech.schat.service;
import javax.imageio.ImageIO; import java.awt.image.BufferedImage; import java.io.*;
public class UploadInspectorTest {
  static int pass=0, fail=0;
  static void expect(String name, boolean ok){ if(ok) pass++; else {fail++; System.out.println("FAIL: "+name);} }
  static boolean rejects(String t, byte[] b){ try{ UploadInspector.verify(t,b); return false;}catch(IllegalArgumentException e){return true;} }
  public static void main(String[] a) throws Exception {
    BufferedImage img=new BufferedImage(40,30,BufferedImage.TYPE_INT_RGB);
    ByteArrayOutputStream o=new ByteArrayOutputStream(); ImageIO.write(img,"png",o); byte[] png=o.toByteArray();
    o=new ByteArrayOutputStream(); ImageIO.write(img,"jpg",o); byte[] jpg=o.toByteArray();
    expect("png ok", !rejects("image/png",png)); expect("jpg ok", !rejects("image/jpeg",jpg));
    expect("png claimed as jpeg rejected", rejects("image/jpeg",png));
    expect("html claimed as png rejected", rejects("image/png","<script>alert(1)</script>".getBytes()));
    expect("exe claimed as pdf rejected", rejects("application/pdf",new byte[]{'M','Z',0,0,0,0}));
    expect("pdf ok", !rejects("application/pdf","%PDF-1.7 ...".getBytes()));
    expect("zip ok", !rejects("application/zip",new byte[]{'P','K',3,4,0}));
    expect("docx w/o zip rejected", rejects("application/vnd.openxmlformats-officedocument.wordprocessingml.document","hello".getBytes()));
    expect("mp4 ok", !rejects("video/mp4",new byte[]{0,0,0,0x18,'f','t','y','p','i','s','o','m'}));
    expect("webm ok", !rejects("audio/webm",new byte[]{0x1A,(byte)0x45,(byte)0xDF,(byte)0xA3,0}));
    expect("txt ok", !rejects("text/plain","hello world".getBytes())); expect("txt with NUL rejected", rejects("text/plain",new byte[]{'a',0,'b'}));
    expect("unknown type rejected", rejects("application/x-msdownload",new byte[]{1,2,3}));
    expect("empty rejected", rejects("image/png",new byte[0]));
    // image bomb: patch IHDR width/height to 60000x60000 (header-only guard must reject without decoding)
    byte[] bomb=png.clone(); int w=60000;
    for(int i=0;i<4;i++){ bomb[16+i]=(byte)(w>>>(24-8*i)); bomb[20+i]=(byte)(w>>>(24-8*i)); }
    expect("image bomb rejected", rejects("image/png",bomb));
    System.out.println("passed="+pass+" failed="+fail);
  }
}
