package org.metadatacenter.cadsr.ingestor.direct;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds synthetic caDSR exports with the element names and nesting of the real DataElement format. Every
 * identifier, label and value here is invented for tests.
 */
final class Synthetic {

  private Synthetic() {
  }

  static String export(String... dataElements) {
    StringBuilder xml = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<DataElementsList>\n");
    int num = 1;
    for (String element : dataElements) {
      xml.append(element.replace("<DataElement>", "<DataElement num=\"" + num++ + "\">"));
    }
    return xml.append("</DataElementsList>\n").toString();
  }

  static Cde cde(String publicId, String version) {
    return new Cde(publicId, version);
  }

  static Domain enumerated(String publicId, String version) {
    return new Domain(publicId, version, "Enumerated", "CHARACTER");
  }

  static Domain nonEnumerated(String publicId, String version, String datatype) {
    return new Domain(publicId, version, "NonEnumerated", datatype);
  }

  static final class Cde {
    private final String publicId;
    private final String version;
    private String longName = "Synthetic question";
    private String definition = "A synthetic data element.";
    private String status = "RELEASED";
    private @Nullable String preferredQuestion;
    private final List<String> alternateQuestions = new ArrayList<>();
    private @Nullable Domain domain;
    private boolean classified = true;

    Cde(String publicId, String version) {
      this.publicId = publicId;
      this.version = version;
      this.longName = "Synthetic question " + publicId;
    }

    Cde name(String value) {
      longName = value;
      return this;
    }

    Cde definition(String value) {
      definition = value;
      return this;
    }

    Cde status(String value) {
      status = value;
      return this;
    }

    Cde question(String value) {
      preferredQuestion = value;
      return this;
    }

    Cde alternate(String value) {
      alternateQuestions.add(value);
      return this;
    }

    Cde unclassified() {
      classified = false;
      return this;
    }

    Cde domain(Domain value) {
      domain = value;
      return this;
    }

    String xml() {
      StringBuilder x = new StringBuilder("  <DataElement>\n");
      x.append("    <PUBLICID>").append(publicId).append("</PUBLICID>\n");
      x.append("    <LONGNAME>").append(esc(longName)).append("</LONGNAME>\n");
      x.append("    <PREFERREDNAME>SYN_").append(publicId).append("</PREFERREDNAME>\n");
      x.append("    <PREFERREDDEFINITION>").append(esc(definition)).append("</PREFERREDDEFINITION>\n");
      x.append("    <VERSION>").append(version).append("</VERSION>\n");
      x.append("    <WORKFLOWSTATUS>").append(status).append("</WORKFLOWSTATUS>\n");
      x.append("    <CONTEXTNAME>SYNTH</CONTEXTNAME>\n    <CONTEXTVERSION>1</CONTEXTVERSION>\n");
      x.append("    <ORIGIN NULL=\"TRUE\"/>\n    <REGISTRATIONSTATUS>Qualified</REGISTRATIONSTATUS>\n");
      x.append(domain == null ? "" : domain.xml());
      x.append("    <REFERENCEDOCUMENTSLIST>\n");
      if (preferredQuestion != null) {
        x.append(reference("Preferred Question Text", preferredQuestion));
      }
      for (String alternate : alternateQuestions) {
        x.append(reference("Alternate Question Text", alternate));
      }
      x.append("    </REFERENCEDOCUMENTSLIST>\n");
      if (classified) {
        x.append("""
                <CLASSIFICATIONSLIST>
                  <CLASSIFICATIONSLIST_ITEM>
                    <ClassificationScheme>
                      <ContextName>SYNTH</ContextName>
                      <ContextVersion>1</ContextVersion>
                      <PreferredName>Synthetic Scheme</PreferredName>
                      <PublicId>9000001</PublicId>
                      <Version>1</Version>
                    </ClassificationScheme>
                    <ClassificationSchemeItemName>Synthetic Item</ClassificationSchemeItemName>
                    <ClassificationSchemeItemType>Category</ClassificationSchemeItemType>
                    <CsiPublicId>9000002</CsiPublicId>
                    <CsiVersion>1</CsiVersion>
                  </CLASSIFICATIONSLIST_ITEM>
                </CLASSIFICATIONSLIST>
            """);
      }
      x.append("  </DataElement>\n");
      return x.toString();
    }

    private static String reference(String type, String text) {
      return "      <REFERENCEDOCUMENTSLIST_ITEM>\n        <Name>CRF Text</Name>\n"
          + "        <OrganizationName NULL=\"TRUE\"/>\n        <DocumentType>" + type + "</DocumentType>\n"
          + "        <DocumentText>" + esc(text) + "</DocumentText>\n        <URL NULL=\"TRUE\"/>\n"
          + "        <Language>ENGLISH</Language>\n      </REFERENCEDOCUMENTSLIST_ITEM>\n";
    }
  }

  static final class Domain {
    private final String publicId;
    private final String version;
    private final String type;
    private String datatype;
    private String longName;
    private String definition = "A synthetic value domain.";
    private @Nullable String unit;
    private @Nullable String displayFormat;
    private @Nullable String minLength;
    private @Nullable String maxLength;
    private @Nullable String decimalPlace;
    private @Nullable String minValue;
    private @Nullable String maxValue;
    private final List<String> values = new ArrayList<>();

    Domain(String publicId, String version, String type, String datatype) {
      this.publicId = publicId;
      this.version = version;
      this.type = type;
      this.datatype = datatype;
      this.longName = "Synthetic domain " + publicId;
    }

    Domain name(String value) {
      longName = value;
      return this;
    }

    Domain definition(String value) {
      definition = value;
      return this;
    }

    Domain datatype(String value) {
      datatype = value;
      return this;
    }

    Domain unit(@Nullable String value) {
      unit = value;
      return this;
    }

    Domain displayFormat(@Nullable String value) {
      displayFormat = value;
      return this;
    }

    Domain lengths(@Nullable String min, @Nullable String max) {
      minLength = min;
      maxLength = max;
      return this;
    }

    Domain range(@Nullable String min, @Nullable String max) {
      minValue = min;
      maxValue = max;
      return this;
    }

    Domain decimals(@Nullable String value) {
      decimalPlace = value;
      return this;
    }

    /** A permissible value with a concept mapping to an invented concept code. */
    Domain pv(String code, @Nullable String meaning, String vmId) {
      return pv(code, meaning, vmId, "1", "C9" + vmId, null);
    }

    Domain pv(String code, @Nullable String meaning, @Nullable String vmId, @Nullable String vmVersion,
        @Nullable String concepts, @Nullable String endDate) {
      StringBuilder x = new StringBuilder("        <PermissibleValues_ITEM>\n");
      x.append("          <VALIDVALUE>").append(esc(code)).append("</VALIDVALUE>\n");
      x.append(optional("VALUEMEANING", meaning));
      x.append("          <MEANINGDESCRIPTION>Description of ").append(esc(String.valueOf(meaning)))
          .append("</MEANINGDESCRIPTION>\n");
      x.append(optional("MEANINGCONCEPTS", concepts));
      x.append(optional("MEANINGCONCEPTORIGIN", concepts == null ? null : "NCI Thesaurus"));
      x.append("          <PVBEGINDATE>1/1/2020 0:0:0</PVBEGINDATE>\n");
      x.append(optional("PVENDDATE", endDate));
      x.append(optional("VMPUBLICID", vmId));
      x.append(optional("VMVERSION", vmVersion));
      x.append("          <VMALTERNATEDEFINITIONS NULL=\"TRUE\"/>\n");
      x.append("        </PermissibleValues_ITEM>\n");
      values.add(x.toString());
      return this;
    }

    String xml() {
      StringBuilder x = new StringBuilder("    <VALUEDOMAIN>\n");
      x.append("      <PublicId>").append(publicId).append("</PublicId>\n");
      x.append("      <PreferredName>SYN_VD_").append(publicId).append("</PreferredName>\n");
      x.append("      <PreferredDefinition>").append(esc(definition)).append("</PreferredDefinition>\n");
      x.append("      <LongName>").append(esc(longName)).append("</LongName>\n");
      x.append("      <Version>").append(version).append("</Version>\n");
      x.append("      <WorkflowStatus>RELEASED</WorkflowStatus>\n");
      x.append("      <ContextName>SYNTH</ContextName>\n      <ContextVersion>1</ContextVersion>\n");
      x.append("      <Datatype>").append(esc(datatype)).append("</Datatype>\n");
      x.append("      <ValueDomainType>").append(type).append("</ValueDomainType>\n");
      x.append("  ").append(optional("UnitOfMeasure", unit));
      x.append("  ").append(optional("DisplayFormat", displayFormat));
      x.append("  ").append(optional("MaximumLength", maxLength));
      x.append("  ").append(optional("MinimumLength", minLength));
      x.append("  ").append(optional("DecimalPlace", decimalPlace));
      x.append("      <CharacterSetName NULL=\"TRUE\"/>\n");
      x.append("  ").append(optional("MaximumValue", maxValue));
      x.append("  ").append(optional("MinimumValue", minValue));
      x.append("      <Origin NULL=\"TRUE\"/>\n");
      x.append("      <PermissibleValues>\n");
      values.forEach(x::append);
      x.append("      </PermissibleValues>\n");
      x.append("      <ValueDomainConcepts/>\n");
      x.append("    </VALUEDOMAIN>\n");
      return x.toString();
    }
  }

  private static String optional(String element, @Nullable String value) {
    return value == null ? "          <" + element + " NULL=\"TRUE\"/>\n"
        : "          <" + element + ">" + esc(value) + "</" + element + ">\n";
  }

  static String esc(String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
