package com.soartv.asset;

import com.soartv.common.ApiResponse;
import com.soartv.common.BizException;
import com.soartv.common.ErrorCode;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.usermodel.Range;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 把上传的剧本文档（txt / md / docx / doc / pdf）抽成纯文本，给画布节点当提示词用。
 *
 * <p>只抽取、不落盘：正文回给前端写进节点，文件本身不留在服务器上（素材上传另走 AssetController）。
 */
@RestController
@RequestMapping("/api/files")
public class FileTextController {

    /** 单文件上限 30MB：再大解析会占满堆，正常剧本远小于这个量级。 */
    private static final long MAX_BYTES = 30L * 1024 * 1024;
    /** 抽出正文上限 40 万字符：生成任务提示词只有 64KB，再多也提交不了。 */
    private static final int MAX_CHARS = 400_000;

    /** 抽取结果：name 原文件名，text 正文，truncated 表示已按上限截断。 */
    public record ExtractedText(String name, String text, int chars, boolean truncated, String format) {
    }

    @PostMapping("/extract-text")
    public ApiResponse<ExtractedText> extractText(@RequestPart("file") MultipartFile file) throws Exception {
        if (file == null || file.isEmpty()) {
            throw BizException.badRequest("请选择要导入的文件");
        }
        if (file.getSize() > MAX_BYTES) {
            throw BizException.badRequest("文件超过 30MB，请先精简后再导入");
        }
        String name = file.getOriginalFilename() == null ? "未命名" : file.getOriginalFilename();
        String format = extensionOf(name);
        byte[] bytes = file.getBytes();
        String text = switch (format) {
            case "txt", "md", "text" -> readPlainText(bytes);
            case "docx" -> readDocx(bytes);
            case "doc" -> readDoc(bytes);
            case "pdf" -> readPdf(bytes);
            default -> throw BizException.badRequest("只支持 txt / md / docx / doc / pdf：" + name);
        };
        text = tidy(text);
        if (text.isBlank()) {
            throw BizException.badRequest(format.equals("pdf")
                    ? "这个 PDF 没有抽出文字：可能是扫描件/图片版，先做 OCR 或换 txt 再导入"
                    : "文件里没有可读文字：" + name);
        }
        boolean truncated = text.length() > MAX_CHARS;
        if (truncated) {
            text = text.substring(0, MAX_CHARS);
        }
        return ApiResponse.ok(new ExtractedText(name, text, text.length(), truncated, format));
    }

    private String readPlainText(byte[] bytes) {
        // 先按 UTF-8 严格解码；出错再按 GBK 试一次（老 Word 另存的中文 txt 常见）
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, Charset.forName("GBK"));
        }
    }

    private String readDocx(byte[] bytes) throws Exception {
        StringBuilder out = new StringBuilder();
        try (XWPFDocument docx = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            for (XWPFParagraph paragraph : docx.getParagraphs()) {
                appendLine(out, paragraph.getText());
            }
            for (XWPFTable table : docx.getTables()) {
                for (XWPFTableRow row : table.getRows()) {
                    StringBuilder line = new StringBuilder();
                    for (XWPFTableCell cell : row.getTableCells()) {
                        if (!line.isEmpty()) {
                            line.append('\t');
                        }
                        line.append(cell.getText());
                    }
                    appendLine(out, line.toString());
                }
            }
        }
        return out.toString();
    }

    private String readDoc(byte[] bytes) throws Exception {
        StringBuilder out = new StringBuilder();
        HWPFDocument doc = new HWPFDocument(new ByteArrayInputStream(bytes));
        try {
            Range range = doc.getRange();
            for (int i = 0; i < range.numParagraphs(); i += 1) {
                appendLine(out, range.getParagraph(i).text());
            }
        } finally {
            doc.close();
        }
        return out.toString();
    }

    private String readPdf(byte[] bytes) throws Exception {
        try (PDDocument pdf = PDDocument.load(new ByteArrayInputStream(bytes))) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            return stripper.getText(pdf);
        }
    }

    /** 空行合并：解析器会在段间塞很多空行，留着会把提示词撑得又长又难读。 */
    private String tidy(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("\r\n", "\n").replace('\r', '\n')
                .replaceAll("[ \\t]+\\n", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .trim();
    }

    private void appendLine(StringBuilder out, String line) {
        if (line == null || line.isBlank()) {
            if (!out.isEmpty() && out.charAt(out.length() - 1) != '\n') {
                out.append('\n');
            }
            return;
        }
        out.append(line.replace('\u00A0', ' ')).append('\n');
    }

    private String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}