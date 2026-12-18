package dev.elide.gradle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

final class ElideTestXml {
    static void write(Path file, String task, ElideTap tap) throws IOException {
        try (var stream = Files.newOutputStream(file)) {
            XMLStreamWriter xml = XMLOutputFactory.newFactory().createXMLStreamWriter(stream, "UTF-8");
            xml.writeStartDocument("UTF-8", "1.0");
            xml.writeStartElement("testsuite");
            xml.writeAttribute("name", task);
            xml.writeAttribute("tests", Integer.toString(tap.results().size()));
            xml.writeAttribute("failures", Long.toString(tap.failures()));
            xml.writeAttribute("errors", "0");
            xml.writeAttribute("skipped", Long.toString(tap.results().stream()
                    .filter(r -> r.status() == ElideTap.Status.SKIPPED).count()));
            xml.writeAttribute("time", Double.toString(tap.results().stream()
                    .mapToDouble(ElideTap.Result::millis).sum() / 1000));
            // CI readers commonly key test cases by the (classname, name) pair.
            var names = new java.util.HashMap<String, java.util.Set<String>>();
            for (var r : tap.results()) {
                xml.writeStartElement("testcase");
                xml.writeAttribute("classname", clean(r.suite()));
                var suite = names.computeIfAbsent(clean(r.suite()), key -> new java.util.HashSet<>());
                String name = clean(r.name());
                String unique = name;
                for (int i = 2; !suite.add(unique); i++) unique = name + " [" + i + "]";
                xml.writeAttribute("name", unique);
                xml.writeAttribute("time", Double.toString(r.millis() / 1000));
                if (r.status() != ElideTap.Status.PASS) {
                    xml.writeStartElement(r.status() == ElideTap.Status.SKIPPED ? "skipped" : "failure");
                    xml.writeAttribute("message", clean(r.detail().lines().findFirst().orElse(r.name())));
                    xml.writeCharacters(clean(r.detail()));
                    xml.writeEndElement();
                }
                output(xml, r.output());
                xml.writeEndElement();
            }
            output(xml, tap.output());
            xml.writeEndElement();
            xml.writeEndDocument();
            xml.close();
        } catch (XMLStreamException e) {
            throw new IOException("Could not write test results to " + file, e);
        }
    }

    private static void output(XMLStreamWriter xml, String text) throws XMLStreamException {
        if (text.isEmpty()) return;
        xml.writeStartElement("system-out");
        xml.writeCharacters(clean(text));
        xml.writeEndElement();
    }

    private static String clean(String text) {
        return text.replaceAll("[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\ufffe\\uffff]", "");
    }
}
