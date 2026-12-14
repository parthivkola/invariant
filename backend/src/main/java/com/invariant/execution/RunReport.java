package com.invariant.execution;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import tools.jackson.databind.JsonNode;

final class RunReport {
    private RunReport() {}

    private record Entry(String name, String result, String message) {}

    static byte[] junit(JsonNode report) {
        List<Entry> cases = new ArrayList<>();
        JsonNode run = report.path("run");
        for (JsonNode result : report.path("results")) {
            String verdict = result.path("verdict").asString("");
            String name = result.path("name").asString();
            if ("FAIL".equals(verdict)) {
                cases.add(new Entry(name,"failure","Breaking comparison finding"));
            } else if (result.path("mandatory").asBoolean() && ("ERROR".equals(verdict)
                    || "INCONCLUSIVE".equals(verdict) || "TERMINAL_ERROR".equals(result.path("state").asString()))) {
                cases.add(new Entry(name,"error","Mandatory evidence unavailable"));
            } else {
                cases.add(new Entry(name,null,null));
            }
        }
        String verdict = run.path("verdict").asString("");
        if ("REPLAY".equals(run.path("mode").asString()) && !"PASS".equals(verdict)) {
            String kind = "FAIL".equals(verdict) ? "failure" : "error";
            if (cases.stream().noneMatch(item -> kind.equals(item.result()))) {
                cases.add(new Entry("Release gate",kind,"Run verdict " + verdict));
            }
        }
        try {
            var bytes = new ByteArrayOutputStream();
            var xml = XMLOutputFactory.newFactory().createXMLStreamWriter(bytes,"UTF-8");
            xml.writeStartDocument("UTF-8","1.0");
            xml.writeStartElement("testsuite");
            xml.writeAttribute("name","Invariant");
            xml.writeAttribute("tests",Integer.toString(cases.size()));
            xml.writeAttribute("failures",Long.toString(cases.stream().filter(c -> "failure".equals(c.result())).count()));
            xml.writeAttribute("errors",Long.toString(cases.stream().filter(c -> "error".equals(c.result())).count()));
            for (Entry entry : cases) {
                xml.writeStartElement("testcase");
                xml.writeAttribute("name",entry.name().replaceAll("[\\p{Cc}\\uFFFE\\uFFFF]"," "));
                if (entry.result() != null) {
                    xml.writeEmptyElement(entry.result());
                    // Portable summaries contain no target payload values.
                    xml.writeAttribute("message",entry.message());
                }
                xml.writeEndElement();
            }
            xml.writeEndElement();
            xml.writeEndDocument();
            xml.close();
            return bytes.toByteArray();
        } catch (XMLStreamException error) {
            throw new IllegalStateException("Could not write the run report.",error);
        }
    }
}
