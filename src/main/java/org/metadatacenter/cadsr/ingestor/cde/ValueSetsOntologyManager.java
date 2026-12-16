package org.metadatacenter.cadsr.ingestor.cde;

import org.metadatacenter.cadsr.cde.schema.DataElement;
import org.metadatacenter.cadsr.ingestor.exception.DuplicatedAxiomException;
import org.metadatacenter.cadsr.ingestor.exception.InvalidIdentifierException;
import org.metadatacenter.cadsr.ingestor.util.GeneralUtil;
import org.metadatacenter.cadsr.ingestor.util.ValueSetUtil;

import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.metadatacenter.constant.OntologyAndValueSetConstants.CADSR_VALUE_SETS_ONTOLOGY_IRI;

/** Writes the legacy updater's two-level CADSR-VS RDF/XML file. Direct imports never use this format. */
public final class ValueSetsOntologyManager {
  private static final String RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#";
  private static final String RDFS = "http://www.w3.org/2000/01/rdf-schema#";
  private static final String OWL = "http://www.w3.org/2002/07/owl#";
  private static final String XSD = "http://www.w3.org/2001/XMLSchema#";
  private static final String DC = "http://purl.org/dc/terms/";
  private static final String SKOS = "http://www.w3.org/2004/02/skos/core#";
  private static final String SCHEMA = "https://schema.org/";

  private record Domain(String id, String version, String name, String definition, Map<String, Value> values) {}
  private static final Map<String, Domain> domains = new LinkedHashMap<>();

  private ValueSetsOntologyManager() {}

  public static void addValueSetToOntology(DataElement element, Set<Value> values) throws DuplicatedAxiomException {
    var domain = element.getVALUEDOMAIN();
    String id = GeneralUtil.getValueOrNull(domain.getPublicId().getContent());
    String version = GeneralUtil.getValueOrNull(domain.getVersion().getContent());
    String label;
    try {
      label = ValueSetUtil.generateValueSetId(id, version);
    } catch (InvalidIdentifierException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
    if (domains.containsKey(label)) {
      return;
    }
    Map<String, Value> members = new LinkedHashMap<>();
    for (Value value : values) {
      String iri = ValueSetUtil.generateValueIRI(label, value);
      if (members.putIfAbsent(iri, value) != null) {
        throw new DuplicatedAxiomException("Duplicate permissible value " + iri);
      }
    }
    domains.put(label, new Domain(id, version, GeneralUtil.getValueOrNull(domain.getPreferredName().getContent()),
        GeneralUtil.getValueOrNull(domain.getPreferredDefinition().getContent()), members));
  }

  public static int getValueSetsCount() {
    return domains.size();
  }

  public static int getValuesCount() {
    return domains.values().stream().mapToInt(domain -> domain.values().size()).sum();
  }

  public static void saveOntology(File file) {
    Path target = file.toPath().toAbsolutePath();
    try {
      Path pending = Files.createTempFile(target.getParent(), "cadsr-vs-", ".xml");
      try {
        try (var stream = new BufferedOutputStream(Files.newOutputStream(pending))) {
          XMLStreamWriter xml = XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(stream, "UTF-8");
          try {
            writeCatalog(xml);
          } finally {
            xml.close();
          }
        }
        Files.move(pending, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(pending);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Cannot save " + target, e);
    } catch (XMLStreamException e) {
      throw new IllegalStateException("Cannot serialize " + target, e);
    }
  }

  private static void writeCatalog(XMLStreamWriter xml) throws XMLStreamException {
    xml.writeStartDocument("UTF-8", "1.0");
    xml.writeStartElement("rdf", "RDF", RDF);
    xml.writeNamespace("rdf", RDF);
    xml.writeNamespace("rdfs", RDFS);
    xml.writeNamespace("owl", OWL);
    xml.writeNamespace("terms", DC);
    xml.writeNamespace("skos", SKOS);
    xml.writeNamespace("schema", SCHEMA);
    xml.writeEmptyElement(OWL, "Ontology");
    xml.writeAttribute(RDF, "about", CADSR_VALUE_SETS_ONTOLOGY_IRI);
    for (String property : List.of(DC + "identifier", DC + "hasVersion", SKOS + "altLabel", SKOS + "notation",
        SKOS + "relatedMatch", SCHEMA + "startTime", SCHEMA + "endTime")) {
      xml.writeEmptyElement(OWL, "AnnotationProperty");
      xml.writeAttribute(RDF, "about", property);
    }
    for (var entry : domains.entrySet()) {
      Domain domain = entry.getValue();
      String parent = CADSR_VALUE_SETS_ONTOLOGY_IRI + entry.getKey();
      startClass(xml, parent, domain.id(), domain.version(), entry.getKey(), domain.definition());
      literal(xml, SKOS, "altLabel", domain.name());
      xml.writeEndElement();
      for (var member : domain.values().entrySet()) {
        Value value = member.getValue();
        startClass(xml, member.getKey(), value.getId(), value.getVersion(), value.getDisplayLabel(), value.getDescription());
        xml.writeEmptyElement(RDFS, "subClassOf");
        xml.writeAttribute(RDF, "resource", parent);
        literal(xml, SKOS, "notation", value.getDbLabel());
        if (value.getTermIri() != null) {
          xml.writeEmptyElement(SKOS, "relatedMatch");
          xml.writeAttribute(RDF, "resource", value.getTermIri());
        }
        literal(xml, SCHEMA, "startTime", value.getBeginDate());
        literal(xml, SCHEMA, "endTime", value.getEndDate());
        xml.writeEndElement();
      }
    }
    xml.writeEndElement();
    xml.writeEndDocument();
  }

  private static void startClass(XMLStreamWriter xml, String iri, String id, String version, String label,
      String description) throws XMLStreamException {
    xml.writeStartElement(OWL, "Class");
    xml.writeAttribute(RDF, "about", iri);
    literal(xml, DC, "identifier", id);
    literal(xml, DC, "hasVersion", version);
    literal(xml, RDFS, "label", label);
    literal(xml, RDFS, "comment", description);
  }

  private static void literal(XMLStreamWriter xml, String namespace, String property, String value)
      throws XMLStreamException {
    if (value != null) {
      xml.writeStartElement(namespace, property);
      xml.writeAttribute(RDF, "datatype", XSD + (SCHEMA.equals(namespace) ? "date" : "string"));
      xml.writeCharacters(value);
      xml.writeEndElement();
    }
  }
}
