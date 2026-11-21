package cn.lkx.kami.support;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;

/** Format: pbkdf2-sha256:600000:base64-salt:base64-derived-key. */
public final class AdminPasswords {
 private AdminPasswords() {}
 public static boolean matches(String password,String encoded) {
  if(password==null||password.length()>1024||encoded==null)return false;
  PBEKeySpec spec=null;
  try {
   String[] parts=encoded.split(":",-1);
   if(parts.length!=4||!parts[0].equals("pbkdf2-sha256"))return false;
   int rounds=Integer.parseInt(parts[1]);if(rounds<600000||rounds>1000000)return false;
   byte[] salt=Base64.getDecoder().decode(parts[2]);byte[] expected=Base64.getDecoder().decode(parts[3]);
   if(salt.length<16||salt.length>64||expected.length!=32)return false;
   char[] chars=password.toCharArray();
   spec=new PBEKeySpec(chars,salt,rounds,256);Arrays.fill(chars,'\0');
   byte[] actual=SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
   try{return MessageDigest.isEqual(expected,actual);}finally{Arrays.fill(actual,(byte)0);}
  }catch(Exception invalid){return false;}finally{if(spec!=null)spec.clearPassword();}
 }
}
