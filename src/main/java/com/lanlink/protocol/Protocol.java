package com.lanlink.protocol;
import java.io.*; import java.nio.*; import java.nio.charset.*; import java.util.Base64;
/** Wire format: unsigned 32-bit big-endian UTF-8 byte length, then one UTF-8 frame. Frame fields are tab-separated; user text fields are Base64URL encoded. */
public final class Protocol {
 public static final int MAX_FRAME=65536; private Protocol(){}
 public static String enc(String s){return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));}
 public static String dec(String s){return new String(Base64.getUrlDecoder().decode(s),StandardCharsets.UTF_8);}
 public static byte[] frame(String s)throws IOException{byte[] b=s.getBytes(StandardCharsets.UTF_8);if(b.length>MAX_FRAME)throw new IOException("Message exceeds 64 KiB");ByteArrayOutputStream o=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(o);d.writeInt(b.length);d.write(b);return o.toByteArray();}
 public static String read(DataInputStream in)throws IOException{int n=in.readInt();if(n<1||n>MAX_FRAME)throw new IOException("Invalid frame length");byte[] b=in.readNBytes(n);if(b.length!=n)throw new EOFException();return decodeUtf8(b);}
 public static String decodeUtf8(byte[] bytes)throws IOException{try{return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();}catch(CharacterCodingException ex){throw new IOException("Malformed UTF-8 frame",ex);}}
 public static String[] fields(String s){return s.split("\\t",-1);}
}
