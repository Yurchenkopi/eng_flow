package ru.yurch.engflow.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.web.util.HtmlUtils;

/**
 * Editable text always retains the scope of each item. Only its HTML
 * presentation elides repeated labels.
 */
final class InvoiceMailBody {

    private static final String WRAP = "overflow-wrap:anywhere;word-break:break-word;";
    private static final String PADDING = "padding:6px 10px;vertical-align:top;" + WRAP;
    private static final String TABLE = "border-collapse:collapse;width:100%;margin:0 0 12px;color:#293d40;";
    private static final String HEADER = "background-color:#edf1f1;font-weight:600;border-bottom:1px solid #bccacc;";
    private static final String PROJECT_RULE = "border-top:2px solid #8da3a6;";
    private static final String CONTRACT_RULE = "border-top:1px solid #aebfc1;";
    private static final String ROW_RULE = "border-top:1px solid #e1e7e7;";

    private InvoiceMailBody() {
    }

    private static String normalize(String value) {
        return value == null ? "" : value.replace("\r\n", "\n").replace('\r', '\n');
    }

    private static int width(String line) {
        int n = line.split("\t", -1).length;
        return n >= 3 && n <= 5 ? n : 0;
    }

    // In a 3-column summary a continuation has no filename. A two-field indented
    // line
    // contains the editable note under that filename (not an ordinary row with
    // blank labels).
    private static boolean noteLine(String line) {
        return line.startsWith("\t") && line.indexOf('\t', 1) < 0;
    }

    private record SummaryEntry(List<String[]> pairs, String filename, String note) {
    }

    private static int summaryEnd(String[] source, int first) {
        int end = first;
        while (end < source.length && (width(source[end]) == 3 || noteLine(source[end]))) {
            end++;
        }
        return end;
    }

    private static List<SummaryEntry> summaryEntries(String[] source, int start, int end) {
        var entries = new ArrayList<SummaryEntry>();
        String lastProject = null;
        String lastContract = null;
        int i = start;
        while (i < end) {
            if (noteLine(source[i])) {
                // Preserve an orphaned, manually entered note rather than silently discarding
                // it.
                entries.add(new SummaryEntry(List.<String[]>of(new String[]{"", "", ""}), "", source[i++].substring(1)));
                continue;
            }
            String[] first = source[i++].split("\t", -1);
            var pairs = new ArrayList<String[]>();
            pairs.add(first);
            while (i < end && !noteLine(source[i]) && source[i].endsWith("\t")) {
                pairs.add(source[i++].split("\t", -1));
            }
            String note = i < end && noteLine(source[i]) ? source[i++].substring(1) : null;
            for (var pair : pairs) {
                if (pair[0].isBlank()) {
                    pair[0] = lastProject == null ? "Проект не указан" : lastProject;
                }
                if (!pair[0].equals(lastProject)) {
                    lastContract = null;
                }
                if (pair[1].isBlank()) {
                    pair[1] = lastContract == null ? "Договор не указан" : lastContract;
                }
                lastProject = pair[0];
                lastContract = pair[1];
            }
            entries.add(new SummaryEntry(pairs, first[2], note));
        }
        return entries;
    }

    private static String[] fullSource(String body) {
        String[] source = normalize(body).split("\n", -1);
        String project = null;
        String contract = null;
        boolean inTable = false;
        for (int i = 0; i < source.length; i++) {
            if (width(source[i]) != 5) {
                inTable = false;
                continue;
            }
            if (!inTable) {
                inTable = true;
                project = null;
                contract = null;
                continue; // Header of a new invoice table.
            }
            String[] fields = source[i].split("\t", -1);
            if (fields[0].isBlank()) {
                fields[0] = project == null ? "Проект не указан" : project;
            }
            if (!fields[0].equals(project)) {
                contract = null;
            }
            if (fields[1].isBlank()) {
                fields[1] = contract == null ? "Договор не указан" : contract;
            }
            project = fields[0];
            contract = fields[1];
            source[i] = String.join("\t", fields);
        }
        return source;
    }

    static String plain(String body, String signature) {
        String[] source = fullSource(body);
        var lines = new ArrayList<String>();
        for (int i = 0; i < source.length;) {
            boolean summary = width(source[i]) == 3;
            lines.add(source[i++]);
            if (summary) {
                int end = summaryEnd(source, i);
                for (var entry : summaryEntries(source, i, end)) {
                    for (String[] pair : entry.pairs()) {
                        lines.add(pair[0] + "\t" + pair[1] + "\t" + entry.filename());
                    }
                    if (entry.note() != null && !entry.note().isBlank()) {
                        lines.add("  " + entry.note());
                    }
                }
                i = end;
            }
        }
        String content = String.join("\n", lines);
        String sign = normalize(signature);
        return sign.isBlank() ? content : content.isBlank() ? sign : content + "\n\n" + sign;
    }

    private static String escaped(String value) {
        return HtmlUtils.htmlEscape(value, "UTF-8");
    }

    private static String paragraph(List<String> paragraph) {
        return "<p style=\"margin:0 0 10px\">" + paragraph.stream().map(InvoiceMailBody::escaped)
                .collect(Collectors.joining("<br>")) + "</p>";
    }

    static String html(String body, String signature) {
        String[] source = fullSource(body);
        var html = new StringBuilder();
        List<String> part = new ArrayList<>();
        int index = 0;
        while (index < source.length) {
            String line = source[index];
            int columns = width(line);
            if (!line.isEmpty() && columns == 0) {
                part.add(line);
                index++;
                continue;
            }
            if (!part.isEmpty()) {
                // The final line immediately preceding a detail table is its filename, not a
                // supplier label.
                String title = columns == 5 ? part.removeLast() : null;
                if (!part.isEmpty()) {
                    html.append(paragraph(part));
                    part.clear();
                }
                if (title != null) {
                    html.append("<p style=\"margin:12px 0 6px;").append(WRAP).append("\"><strong>")
                            .append(escaped(title)).append("</strong></p>");
                }
            }
            if (columns == 0) {
                index++;
            } else {
                index = table(html, source, index, columns);
            }
        }
        if (!part.isEmpty()) {
            html.append(paragraph(part));
        }
        if (!normalize(signature).isBlank()) {
            html.append(paragraph(Arrays.asList(normalize(signature).split("\n", -1))));
        }
        return html.toString();
    }

    private static int table(StringBuilder out, String[] source, int index, int columns) {
        out.append("<table cellpadding=\"0\" cellspacing=\"0\" style=\"").append(TABLE).append("\"><thead><tr>");
        String[] headings = source[index++].split("\t", -1);
        for (int j = 0; j < columns; j++) {
            cell(out, "th", HEADER, headings[j], columns != 3 && j == columns - 1);
        }
        out.append("</tr></thead><tbody>");
        if (columns == 3) {
            int end = summaryEnd(source, index);
            summaryRows(out, summaryEntries(source, index, end));
            out.append("</tbody></table>");
            return end;
        }
        String[] prev = null;
        while (index < source.length && width(source[index]) == columns) {
            String[] row = source[index++].split("\t", -1);
            boolean newProject = prev == null || !row[0].equals(prev[0]);
            boolean newContract = newProject || columns == 5 && !row[1].equals(prev[1]);
            String rule = prev == null ? "" : newProject ? PROJECT_RULE : newContract ? CONTRACT_RULE : ROW_RULE;
            out.append("<tr>");
            for (int j = 0; j < columns; j++) {
                String style = j == 0 ? "font-weight:700;" : j == 1 && columns == 5 ? "font-weight:600;" : "";
                boolean omitted = j == 0 && !newProject || columns == 5 && j == 1 && !newContract;
                cell(out, "td", style + rule, omitted ? "" : row[j], j == columns - 1);
            }
            out.append("</tr>");
            prev = row;
        }
        out.append("</tbody></table>");
        return index;
    }

    private static void summaryRows(StringBuilder out, List<SummaryEntry> entries) {
        String[] previous = null;
        boolean first = true;
        for (var entry : entries) {
            boolean distributed = entry.pairs().size() > 1 || entry.note() != null;
            for (int i = 0; i < entry.pairs().size(); i++) {
                String[] pair = entry.pairs().get(i);
                boolean newProject = distributed || previous == null || !pair[0].equals(previous[0]);
                boolean newContract = newProject || !pair[1].equals(previous[1]);
                String rule = i > 0 || first ? "" : newProject ? PROJECT_RULE : newContract ? CONTRACT_RULE : ROW_RULE;
                out.append("<tr>");
                cell(out, "td", "font-weight:700;" + rule, newProject ? pair[0] : "", false);
                cell(out, "td", "font-weight:600;" + rule, newContract ? pair[1] : "", false);
                if (i == 0) {
                    out.append("<td");
                    if (entry.pairs().size() > 1) {
                        out.append(" rowspan=\"").append(entry.pairs().size()).append('"');
                    }
                    out.append(" style=\"").append(PADDING).append(rule).append("text-align:left;\">")
                            .append(escaped(entry.filename()));
                    if (entry.note() != null && !entry.note().isBlank()) {
                        out.append("<br><span style=\"color:#586c70;font-size:0.9em;\">")
                                .append(escaped(entry.note())).append("</span>");
                    }
                    out.append("</td>");
                }
                out.append("</tr>");
                first = false;
                previous = distributed ? null : pair;
            }
        }
    }

    private static void cell(StringBuilder out, String tag, String style, String value, boolean right) {
        out.append('<').append(tag).append(" style=\"").append(PADDING).append(style)
                .append(right ? "text-align:right;" : "text-align:left;").append("\">").append(escaped(value))
                .append("</").append(tag).append('>');
    }
}
