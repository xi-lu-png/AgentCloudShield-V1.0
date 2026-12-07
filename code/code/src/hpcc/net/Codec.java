package hpcc.net; // 网络部署所在包

import hpcc.scheme.KeyServer; // KS 数据结构
import it.unisa.dia.gas.jpbc.Element; // 群元素
import it.unisa.dia.gas.jpbc.Pairing; // 配对

import java.util.ArrayList; // 列表
import java.util.List; // 列表接口

/**
 * Serialization of registration requests and file tags as message fields.
 * 将注册请求与文件标签序列化为报文字段。
 */
public final class Codec { // 编解码工具
    private Codec() {} // 禁止实例化

    /** Encode a user registration. 编码用户注册请求。 */
    public static byte[][] reg(KeyServer.UserRegistration r) { // 输入注册请求
        List<byte[]> f = new ArrayList<>(); // 字段列表
        f.add(Wire.str(r.id)); f.add(r.A.toBytes()); f.add(r.Z.toBytes()); f.add(r.uDigest); f.add(Wire.i32(r.s)); f.add(r.pop.toBytes()); // 固定字段
        f.add(Wire.i32(r.S.length)); // 集合 S 大小
        for (int i = 0; i < r.S.length; i++) { f.add(Wire.i32(r.S[i])); f.add(r.B[i].toBytes()); } // S 与 B
        return f.toArray(new byte[0][]); // 返回数组
    } // 结束 reg

    /** Decode a user registration. 解码用户注册请求。 */
    public static KeyServer.UserRegistration reg(Pairing p, byte[][] f) { // 输入字段
        KeyServer.UserRegistration r = new KeyServer.UserRegistration(); // 新建
        r.id = Wire.str(f[0]); r.A = p.getG1().newElementFromBytes(f[1]).getImmutable(); r.Z = p.getG1().newElementFromBytes(f[2]).getImmutable(); // 字段 ID、A、Z
        r.uDigest = f[3]; r.s = Wire.i32(f[4]); r.pop = p.getG1().newElementFromBytes(f[5]).getImmutable(); // 字段 dig(U)、s 与 PoP
        int k = Wire.i32(f[6]); r.S = new int[k]; r.B = new Element[k]; // 集合大小
        for (int i = 0; i < k; i++) { r.S[i] = Wire.i32(f[7 + 2 * i]); r.B[i] = p.getG1().newElementFromBytes(f[8 + 2 * i]).getImmutable(); } // S 与 B
        return r; // 返回
    } // 结束 reg

    /** Encode a file tag. 编码文件标签。 */
    public static byte[][] tag(KeyServer.FileTag t) { // 输入标签
        return new byte[][]{Wire.str(t.id), t.A.toBytes(), Wire.str(t.name), Wire.i32(t.ver), Wire.i32(t.n), Wire.i32(t.s), // 字段
                hpcc.util.CryptoUtil.longToBytes(t.len), Wire.i32(t.blockBytes), t.sig.toBytes()}; // 字段
    } // 结束 tag

    /** Decode a file tag. 解码文件标签。 */
    public static KeyServer.FileTag tag(Pairing p, byte[][] f) { // 输入字段
        KeyServer.FileTag t = new KeyServer.FileTag(); // 新建
        t.id = Wire.str(f[0]); t.A = p.getG1().newElementFromBytes(f[1]).getImmutable(); t.name = Wire.str(f[2]); // 字段 ID、A、name
        t.ver = Wire.i32(f[3]); t.n = Wire.i32(f[4]); t.s = Wire.i32(f[5]); // 字段 ver、n、s
        long len = 0; for (int i = 0; i < 8; i++) len = (len << 8) | (f[6][i] & 0xff); t.len = len; // 文件长度 |F|
        t.blockBytes = Wire.i32(f[7]); t.sig = p.getG1().newElementFromBytes(f[8]).getImmutable(); // 字段 L_b 与签名 Sig
        return t; // 返回
    } // 结束 tag
} // 结束 Codec
