package hpcc.util; // 工具类包

import java.io.BufferedWriter; // 缓冲写出，提高写 CSV 效率
import java.io.IOException; // IO 异常
import java.nio.charset.StandardCharsets; // UTF-8 编码写出
import java.nio.file.Files; // 文件与目录工具
import java.nio.file.Path; // 路径类型
import java.util.List; // 行列表

/**
 * 简易 CSV 写出器：自动创建父目录，按 UTF-8 写入表头与数据行。
 */
public final class CsvWriter { // final 工具类
    private CsvWriter() {} // 禁止实例化

    /** 将 header 与 rows 写入 path 指定的 CSV 文件。 */
    public static void write(Path path, String header, List<String> rows) throws IOException { // path 目标文件，header 首行，rows 数据行
        Files.createDirectories(path.getParent()); // 若 data/实验x 目录不存在则创建
        try (BufferedWriter w = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) { // 打开 UTF-8 写入流（自动关闭）
            w.write(header); // 写表头
            w.newLine(); // 换行
            for (String row : rows) { // 遍历每一行数据
                w.write(row); // 写一行 CSV
                w.newLine(); // 换行
            } // 结束行循环
        } // 结束 try-with-resources，关闭文件
    } // 结束 write
} // 结束 CsvWriter
