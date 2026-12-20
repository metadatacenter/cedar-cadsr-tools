package org.metadatacenter.cadsr.ingestor.direct.source;

import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads caDSR CDE exports from local files. A source can be an XML file whose root is {@code DataElementsList} or a
 * single {@code DataElement}, a ZIP archive of such files, or a directory containing either. Files are read in
 * name order so that the same inputs always produce the same records in the same order.
 *
 * <p>The reader resolves no DTD and no external entity and makes no network request. It replaces characters that
 * XML 1.0 forbids with U+FFFD and reports how many it replaced, because the caDSR exports are known to contain them.
 * A permissible value code that contains a replacement character is later refused by the mapper rather than
 * imported with an altered code.
 */
public final class CadsrXmlReader {

  public static final String PREFERRED_QUESTION_TEXT = "Preferred Question Text";
  public static final String ALTERNATE_QUESTION_TEXT = "Alternate Question Text";
  public static final String CATEGORY_ROOT_ID = "CADSR-CATEGORY-ID";

  /** A source file or archive entry that was read. */
  public record SourceFile(String name, String sha256, int records, int replacedCharacters) {
  }

  /** The records read from all sources, the files they came from and any problems found while reading. */
  public record ReadResult(List<SourceCde> cdes, List<SourceFile> files, List<Finding> findings) {
  }

  private final List<SourceCde> cdes = new ArrayList<>();
  private final List<SourceFile> files = new ArrayList<>();
  private final List<Finding> findings = new ArrayList<>();

  public static ReadResult read(List<Path> sources) throws IOException {
    CadsrXmlReader reader = new CadsrXmlReader();
    List<Path> expanded = new ArrayList<>();
    for (Path source : sources) {
      if (Files.isDirectory(source)) {
        try (Stream<Path> walk = Files.walk(source)) {
          walk.filter(Files::isRegularFile)
              .filter(p -> isXml(p.getFileName().toString()) || isZip(p.getFileName().toString()))
              .sorted()
              .forEach(expanded::add);
        }
      } else if (Files.isRegularFile(source)) {
        expanded.add(source);
      } else {
        throw new IOException("Source does not exist or is not readable: " + source);
      }
    }
    for (Path path : expanded) {
      String name = path.getFileName().toString();
      if (isZip(name)) {
        reader.readZip(path);
      } else {
        byte[] bytes = Files.readAllBytes(path);
        reader.readXml(name, bytes);
      }
    }
    return new ReadResult(List.copyOf(reader.cdes), List.copyOf(reader.files), List.copyOf(reader.findings));
  }

  /** Reads one XML document held in memory. Intended for tests and for callers that already hold the bytes. */
  public static ReadResult readXml(String name, String xml) {
    CadsrXmlReader reader = new CadsrXmlReader();
    reader.readXml(name, xml.getBytes(StandardCharsets.UTF_8));
    return new ReadResult(List.copyOf(reader.cdes), List.copyOf(reader.files), List.copyOf(reader.findings));
  }

  private static boolean isXml(String name) {
    return name.toLowerCase(Locale.ROOT).endsWith(".xml");
  }

  private static boolean isZip(String name) {
    return name.toLowerCase(Locale.ROOT).endsWith(".zip");
  }

  private void readZip(Path path) throws IOException {
    try (ZipFile zip = new ZipFile(path.toFile())) {
      List<ZipEntry> entries = new ArrayList<>();
      zip.stream().filter(e -> !e.isDirectory() && isXml(e.getName())).forEach(entries::add);
      entries.sort((a, b) -> a.getName().compareTo(b.getName()));
      for (ZipEntry entry : entries) {
        try (InputStream in = zip.getInputStream(entry)) {
          readXml(path.getFileName() + "!" + entry.getName(), in.readAllBytes());
        }
      }
    }
  }

  private void readXml(String name, byte[] bytes) {
    String text = new String(bytes, StandardCharsets.UTF_8);
    StringBuilder clean = new StringBuilder(text.length());
    int[] replaced = {0};
    text.codePoints().forEach(cp -> {
      if (isValidXmlCharacter(cp)) {
        clean.appendCodePoint(cp);
      } else {
        clean.append('�');
        replaced[0]++;
      }
    });
    int before = cdes.size();
    try {
      parse(name, clean.toString());
    } catch (XMLStreamException e) {
      findings.add(Finding.error("source-unreadable", "file:" + name,
          "The file is not well-formed XML and was skipped: " + e.getMessage()));
    }
    int records = cdes.size() - before;
    files.add(new SourceFile(name, sha256(bytes), records, replaced[0]));
    if (replaced[0] > 0) {
      findings.add(Finding.warning("invalid-xml-characters-replaced", "file:" + name,
          replaced[0] + " characters that XML 1.0 forbids were replaced with U+FFFD."));
    }
    if (records == 0) {
      findings.add(Finding.warning("no-data-elements", "file:" + name, "The file contains no DataElement records."));
    }
  }

  private void parse(String name, String xml) throws XMLStreamException {
    XMLInputFactory factory = XMLInputFactory.newInstance();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false);
    factory.setProperty(XMLInputFactory.IS_COALESCING, true);
    trySet(factory, XMLConstants.ACCESS_EXTERNAL_DTD, "");
    XMLStreamReader stream = factory.createXMLStreamReader(new StringReader(xml));
    Deque<XmlNode> open = new ArrayDeque<>();
    int ordinal = 0;
    try {
      while (stream.hasNext()) {
        int event = stream.next();
        if (event == XMLStreamConstants.START_ELEMENT) {
          String element = stream.getLocalName();
          if (open.isEmpty() && !"DataElement".equals(element)) {
            continue;
          }
          boolean nullMarked = "TRUE".equalsIgnoreCase(stream.getAttributeValue(null, "NULL"));
          XmlNode node = new XmlNode(element, nullMarked);
          for (int i = 0; i < stream.getAttributeCount(); i++) {
            String attribute = stream.getAttributeLocalName(i);
            if (!("NULL".equals(attribute) && nullMarked) && !("num".equals(attribute) && open.isEmpty())) {
              node.markUnreviewedAttribute();
            }
          }
          if (!open.isEmpty()) {
            open.peek().addChild(node);
          }
          open.push(node);
        } else if (event == XMLStreamConstants.CHARACTERS || event == XMLStreamConstants.CDATA
            || event == XMLStreamConstants.SPACE) {
          if (!open.isEmpty()) {
            open.peek().appendText(stream.getText());
          }
        } else if (event == XMLStreamConstants.END_ELEMENT) {
          if (open.isEmpty()) {
            continue;
          }
          XmlNode closed = open.pop();
          if (open.isEmpty()) {
            ordinal++;
            toCde(closed, name + "#" + ordinal);
          }
        }
      }
    } finally {
      stream.close();
    }
  }

  private static void trySet(XMLInputFactory factory, String property, Object value) {
    try {
      factory.setProperty(property, value);
    } catch (IllegalArgumentException ignored) {
      // Not every StAX implementation recognizes the JAXP access properties. DTD support is already off.
    }
  }

  private void toCde(XmlNode element, String sourceRef) {
    String publicId = element.text("PUBLICID");
    String version = element.text("VERSION");
    if (publicId == null || version == null) {
      findings.add(Finding.error("cde-identity-missing", "record:" + sourceRef,
          "The record has no CDE public ID or version and was skipped."));
      return;
    }
    String preferredQuestion = null;
    Set<String> alternates = new LinkedHashSet<>();
    XmlNode references = element.child("REFERENCEDOCUMENTSLIST");
    if (references != null) {
      for (XmlNode item : references.children("REFERENCEDOCUMENTSLIST_ITEM")) {
        String type = item.text("DocumentType");
        String documentText = item.text("DocumentText");
        if (documentText == null) {
          continue;
        }
        if (PREFERRED_QUESTION_TEXT.equals(type)) {
          if (preferredQuestion == null) {
            preferredQuestion = documentText;
          } else if (!preferredQuestion.equals(documentText)) {
            findings.add(Finding.warning("multiple-preferred-questions", "cde:" + publicId + "v" + version,
                "The record has more than one preferred question text. The first in source order is used."));
          }
        } else if (ALTERNATE_QUESTION_TEXT.equals(type)) {
          alternates.add(documentText);
        }
      }
    }
    XmlNode domainElement = element.child("VALUEDOMAIN");
    SourceValueDomain domain = domainElement == null ? null : toDomain(domainElement, element);
    cdes.add(new SourceCde(publicId, version, element.text("LONGNAME"), element.text("PREFERREDNAME"),
        element.text("PREFERREDDEFINITION"), element.text("WORKFLOWSTATUS"), element.text("CONTEXTNAME"),
        preferredQuestion, new ArrayList<>(alternates), categoryIds(element), domain, sourceRef));
  }

  private static SourceValueDomain toDomain(XmlNode vd, XmlNode cde) {
    List<SourcePermissibleValue> values = new ArrayList<>();
    XmlNode permissible = vd.child("PermissibleValues");
    if (permissible != null) {
      int order = 0;
      for (XmlNode item : permissible.children("PermissibleValues_ITEM")) {
        List<String> alternates = new ArrayList<>();
        String alternate = item.text("VMALTERNATEDEFINITIONS");
        if (alternate != null) {
          alternates.add(alternate);
        }
        values.add(new SourcePermissibleValue(
            item.exactText("VALIDVALUE"),
            item.text("VALUEMEANING"),
            item.text("MEANINGDESCRIPTION"),
            item.text("MEANINGCONCEPTS"),
            item.text("MEANINGCONCEPTORIGIN"),
            item.text("MEANINGCONCEPTDISPLAYORDER"),
            item.text("PVBEGINDATE"),
            item.text("PVENDDATE"),
            item.text("VMPUBLICID"),
            item.text("VMVERSION"),
            alternates,
            order++));
      }
    }
    return new SourceValueDomain(vd.text("PublicId"), vd.text("Version"), vd.text("LongName"),
        vd.text("PreferredName"), vd.text("PreferredDefinition"), vd.text("WorkflowStatus"), vd.text("ContextName"),
        vd.text("Datatype"), vd.text("ValueDomainType"), vd.text("UnitOfMeasure"), vd.text("DisplayFormat"),
        vd.text("MinimumLength"), vd.text("MaximumLength"), vd.text("DecimalPlace"), vd.text("MinimumValue"),
        vd.text("MaximumValue"), values, BooleanReview.inspect(cde, vd));
  }

  /**
   * The caDSR category identifiers of a CDE, computed exactly as the legacy category ingestion computes them so that
   * the identifiers resolve against the category tree that tool maintains.
   */
  static List<String> categoryIds(XmlNode element) {
    Set<String> ids = new LinkedHashSet<>();
    XmlNode classifications = element.child("CLASSIFICATIONSLIST");
    if (classifications == null) {
      return List.of();
    }
    for (XmlNode item : classifications.children("CLASSIFICATIONSLIST_ITEM")) {
      XmlNode scheme = item.child("ClassificationScheme");
      if (scheme == null) {
        continue;
      }
      String contextLocalId = localId(scheme.text("ContextName"), null, scheme.text("ContextVersion"));
      String schemeLocalId = localId(scheme.text("PreferredName"), scheme.text("PublicId"), scheme.text("Version"));
      String itemLocalId = localId(item.text("ClassificationSchemeItemName"), item.text("CsiPublicId"),
          item.text("CsiVersion"));
      ids.add(CATEGORY_ROOT_ID + "/" + contextLocalId + "/" + schemeLocalId + "/" + itemLocalId);
    }
    return new ArrayList<>(ids);
  }

  private static String localId(@Nullable String name, @Nullable String publicId, @Nullable String version) {
    String id = (publicId != null ? publicId : String.valueOf(name)) + "_V" + version;
    return id.replaceAll("\\s", "").replace("/", "");
  }

  private static boolean isValidXmlCharacter(int cp) {
    return cp == 0x9 || cp == 0xA || cp == 0xD
        || (cp >= 0x20 && cp <= 0xD7FF)
        || (cp >= 0xE000 && cp <= 0xFFFD)
        || (cp >= 0x10000 && cp <= 0x10FFFF);
  }

  static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
