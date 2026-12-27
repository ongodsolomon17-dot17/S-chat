package com.stech.schat.service;
import java.nio.charset.StandardCharsets;
public class TotpAndSecretBoxTest {
  static int ok=0,bad=0; static void eq(String n,Object a,Object b){ if(a.equals(b)) ok++; else {bad++; System.out.println("FAIL "+n+": "+a+" != "+b);} }
  public static void main(String[] x){
    byte[] k="12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    // RFC 6238 Appendix B (SHA-1), last 6 digits of the published 8-digit values
    eq("t=59", TotpUtil.code(k,59/30), "287082");
    eq("t=1111111109", TotpUtil.code(k,1111111109L/30), "081804");
    eq("t=1111111111", TotpUtil.code(k,1111111111L/30), "050471");
    eq("t=1234567890", TotpUtil.code(k,1234567890L/30), "005924");
    eq("t=2000000000", TotpUtil.code(k,2000000000L/30), "279037");
    eq("t=20000000000", TotpUtil.code(k,20000000000L/30), "353130");
    String sec=TotpUtil.base32(k); eq("base32 vector", sec, "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
    eq("unbase32 roundtrip", new String(TotpUtil.unbase32(sec),StandardCharsets.US_ASCII), "12345678901234567890");
    String gen=TotpUtil.generateSecret(); eq("secret length", gen.length(), 32); eq("secret roundtrip", TotpUtil.base32(TotpUtil.unbase32(gen)), gen);
    // verification: exact step, +/-1 drift, 2 steps off, wrong code, malformed
    long t=1234567890L, step=t/30;
    eq("verify exact", TotpUtil.verify(sec,"005924",t,1), step);
    eq("verify drift -1", TotpUtil.verify(sec, TotpUtil.code(k,step-1), t,1), step-1);
    eq("verify drift +1", TotpUtil.verify(sec, TotpUtil.code(k,step+1), t,1), step+1);
    eq("reject 2 steps off", TotpUtil.verify(sec, TotpUtil.code(k,step-2), t,1), -1L);
    eq("reject wrong", TotpUtil.verify(sec,"000000",t,1), -1L);
    eq("reject malformed", TotpUtil.verify(sec,"12ab56",t,1), -1L);
    eq("reject null", TotpUtil.verify(sec,null,t,1), -1L);
    eq("uri", TotpUtil.otpauthUri("S-Chat","alice",sec), "otpauth://totp/S-Chat:alice?secret="+sec+"&issuer=S-Chat&algorithm=SHA1&digits=6&period=30");
    SecretBox box=new SecretBox("pass"); String enc=box.encrypt(sec);
    eq("box roundtrip", box.decrypt(enc), sec); eq("box random iv", box.encrypt(sec).equals(enc), false);
    boolean threw=false; try{ new SecretBox("other").decrypt(enc);}catch(IllegalStateException e){threw=true;} eq("wrong key fails", threw, true);
    System.out.println("passed="+ok+" failed="+bad);
  }
}
