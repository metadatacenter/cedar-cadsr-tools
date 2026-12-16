package org.metadatacenter.cadsr.ingestor.direct;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metadatacenter.cadsr.ingestor.direct.model.Finding;
import org.metadatacenter.cadsr.ingestor.direct.source.CadsrXmlReader;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceCde;
import org.metadatacenter.cadsr.ingestor.direct.source.SourcePermissibleValue;
import org.metadatacenter.cadsr.ingestor.direct.source.SourceValueDomain;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Reading synthetic exports in the DataElement format, without any network or DTD access. */
class CadsrXmlReaderTest {

  private static boolean has(List<Finding> findings, String code) {
    return findings.stream().anyMatch(f -> f.code().equals(code));
  }

  @Test
  void readsIdentityQuestionsCategoriesAndExactCodes() {
    String xml = Synthetic.export(Synthetic.cde("7600001", "2.1").name("Tumor & grade")
        .question("What is the grade?").alternate("Grade").alternate("Grade")
        .domain(Synthetic.enumerated("8600001", "3").pv("01", "Grade 1", "6600001").pv(" 2 ", "Grade 2", "6600002"))
        .xml());
    CadsrXmlReader.ReadResult read = CadsrXmlReader.readXml("export.xml", xml);
    assertEquals(1, read.cdes().size());
    SourceCde cde = read.cdes().get(0);
    assertEquals("7600001", cde.publicId());
    assertEquals("2.1", cde.version());
    assertEquals("Tumor & grade", cde.longName());
    assertEquals("RELEASED", cde.workflowStatus());
    assertEquals("What is the grade?", cde.preferredQuestion());
    assertEquals(List.of("Grade"), cde.alternateQuestions(), "Duplicate alternates collapse");
    assertEquals(List.of("CADSR-CATEGORY-ID/SYNTH_V1/9000001_V1/9000002_V1"), cde.categoryIds());
    assertEquals("export.xml#1", cde.sourceRef());
    SourceValueDomain domain = Checks.present(cde.valueDomain(), "the value domain of the data element");
    assertEquals("8600001", domain.publicId());
    assertEquals("3", domain.version());
    List<SourcePermissibleValue> values = domain.permissibleValues();
    assertEquals("01", values.get(0).code(), "Leading zeros are kept");
    assertEquals(" 2 ", values.get(1).code(), "The code is kept exactly, including surrounding spaces");
    assertEquals("Grade 2", values.get(1).meaning());
    assertEquals(1, read.files().size());
    assertEquals(1, read.files().get(0).records());
    assertEquals(64, read.files().get(0).sha256().length());
  }

  @Test
  void nullMarkedElementsReadAsAbsent() {
    String xml = Synthetic.export(Synthetic.cde("7600002", "1").unclassified()
        .domain(Synthetic.nonEnumerated("8600002", "1", "CHARACTER")).xml());
    SourceCde cde = CadsrXmlReader.readXml("export.xml", xml).cdes().get(0);
    assertNull(cde.preferredQuestion());
    assertTrue(cde.alternateQuestions().isEmpty());
    assertTrue(cde.categoryIds().isEmpty());
    SourceValueDomain domain = Checks.present(cde.valueDomain(), "the value domain of the data element");
    assertNull(domain.unitOfMeasure());
    assertNull(domain.maximumLength());
    assertTrue(domain.permissibleValues().isEmpty());
  }

  @Test
  void conflictingPreferredQuestionsKeepTheFirstAndWarn() {
    String xml = Synthetic.export(Synthetic.cde("7600003", "1").question("First?")
        .domain(Synthetic.nonEnumerated("8600003", "1", "CHARACTER")).xml()
        .replace("</REFERENCEDOCUMENTSLIST>", "<REFERENCEDOCUMENTSLIST_ITEM><DocumentType>Preferred Question Text"
            + "</DocumentType><DocumentText>Second?</DocumentText></REFERENCEDOCUMENTSLIST_ITEM>"
            + "</REFERENCEDOCUMENTSLIST>"));
    CadsrXmlReader.ReadResult read = CadsrXmlReader.readXml("export.xml", xml);
    assertEquals("First?", read.cdes().get(0).preferredQuestion());
    assertTrue(has(read.findings(), "multiple-preferred-questions"));
  }

  @Test
  void forbiddenCharactersAreReplacedAndCounted() {
    String xml = Synthetic.export(Synthetic.cde("7600004", "1").name("Bad\u0001name")
        .domain(Synthetic.enumerated("8600004", "1").pv("A\u0002", "Bad code", "6600004")).xml());
    CadsrXmlReader.ReadResult read = CadsrXmlReader.readXml("export.xml", xml);
    assertEquals("Bad�name", read.cdes().get(0).longName());
    assertEquals("A�", Checks.present(read.cdes().get(0).valueDomain(), "the value domain of the data element")
        .permissibleValues().get(0).code());
    assertEquals(2, read.files().get(0).replacedCharacters());
    assertTrue(has(read.findings(), "invalid-xml-characters-replaced"));
  }

  @Test
  void recordsWithoutIdentityAndMalformedFilesAreReported() {
    String missing = Synthetic.export(Synthetic.cde("7600005", "1").xml().replace("<PUBLICID>7600005</PUBLICID>", ""));
    CadsrXmlReader.ReadResult read = CadsrXmlReader.readXml("missing.xml", missing);
    assertTrue(read.cdes().isEmpty());
    assertTrue(has(read.findings(), "cde-identity-missing"));

    CadsrXmlReader.ReadResult broken = CadsrXmlReader.readXml("broken.xml", "<DataElementsList><DataElement>");
    assertTrue(has(broken.findings(), "source-unreadable"));
    assertTrue(has(broken.findings(), "no-data-elements"));
  }

  @Test
  void externalEntitiesAreNeverResolved(@TempDir Path dir) throws Exception {
    Path secret = dir.resolve("secret.txt");
    Files.writeString(secret, "TOP-SECRET-CONTENT");
    String xml = "<?xml version=\"1.0\"?>\n<!DOCTYPE DataElementsList [<!ENTITY xxe SYSTEM \""
        + secret.toUri() + "\">]>\n" + Synthetic.export(Synthetic.cde("7600006", "1").name("Name &xxe; end").xml())
        .substring("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n".length());
    CadsrXmlReader.ReadResult read = CadsrXmlReader.readXml("xxe.xml", xml);
    for (SourceCde cde : read.cdes()) {
      assertFalse(String.valueOf(cde.longName()).contains("TOP-SECRET"), cde.longName());
    }
    for (Finding finding : read.findings()) {
      assertFalse(String.valueOf(finding.detail()).contains("TOP-SECRET"));
    }
  }

  @Test
  void directoriesAndArchivesAreReadInNameOrder(@TempDir Path dir) throws Exception {
    Files.writeString(dir.resolve("b.xml"), Synthetic.export(Synthetic.cde("7600008", "1").xml()));
    Files.writeString(dir.resolve("a.xml"), Synthetic.export(Synthetic.cde("7600007", "1").xml()));
    Files.writeString(dir.resolve("notes.txt"), "ignored");
    try (OutputStream file = Files.newOutputStream(dir.resolve("c.zip"));
         ZipOutputStream zip = new ZipOutputStream(file)) {
      zip.putNextEntry(new ZipEntry("z.xml"));
      zip.write(Synthetic.export(Synthetic.cde("7600010", "1").xml()).getBytes(StandardCharsets.UTF_8));
      zip.putNextEntry(new ZipEntry("y.xml"));
      zip.write(Synthetic.export(Synthetic.cde("7600009", "1").xml()).getBytes(StandardCharsets.UTF_8));
      zip.closeEntry();
    }
    CadsrXmlReader.ReadResult read = CadsrXmlReader.read(List.of(dir));
    assertEquals(List.of("7600007", "7600008", "7600009", "7600010"),
        read.cdes().stream().map(SourceCde::publicId).toList());
    assertEquals(List.of("a.xml", "b.xml", "c.zip!y.xml", "c.zip!z.xml"),
        read.files().stream().map(CadsrXmlReader.SourceFile::name).toList());
  }
}
