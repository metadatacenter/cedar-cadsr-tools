package org.metadatacenter.cadsr.ingestor.direct.source;

import org.jspecify.annotations.Nullable;
import org.metadatacenter.cadsr.ingestor.cde.CadsrConstants;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Inspect the original XML before scalar extraction can discard restrictions or malformed lists. */
public final class BooleanReview {
  private BooleanReview() {}

  private static final Set<String> DOMAIN_METADATA = Set.of("PublicId", "Version", "PreferredName",
      "PreferredDefinition", "LongName", "WorkflowStatus", "ContextName", "ContextVersion", "ConceptualDomain",
      "Datatype", "ValueDomainType", "Representation");
  private static final Set<String> CDE_METADATA = Set.of("PUBLICID", "VERSION", "LONGNAME", "PREFERREDNAME",
      "PREFERREDDEFINITION", "WORKFLOWSTATUS", "CONTEXTNAME", "CONTEXTVERSION", "DATAELEMENTCONCEPT",
      "CLASSIFICATIONSLIST", "ALTERNATENAMELIST", "VALUEDOMAIN", "RAI", "REFERENCEDOCUMENTSLIST");

  public static boolean matches(@Nullable String datatype) {
    if (datatype == null) return false;
    String lower = datatype.toLowerCase(Locale.ROOT);
    return lower.contains("bool") || lower.contains("iso21090bl");
  }

  private static boolean reviewed(@Nullable String id, @Nullable String version, @Nullable String datatype) {
    return "2178538".equals(id) && "1".equals(version) && CadsrConstants.JAVA_BOOLEAN.equals(datatype);
  }

  static @Nullable String inspect(XmlNode cde, XmlNode domain) {
    if (!reviewed(domain.text("PublicId"), domain.text("Version"), domain.text("Datatype"))
        || "Enumerated".equals(domain.text("ValueDomainType"))) return null;
    if (!"RELEASED".equals(cde.text("WORKFLOWSTATUS"))) return "CDE is not released";
    XmlNode references = cde.child("REFERENCEDOCUMENTSLIST");
    if (references != null) {
      if (!references.isNullMarked() && !String.valueOf(references.rawText()).isBlank()) return "Reference text";
      for (XmlNode item : references.children()) {
        String kind = item.text("DocumentType");
        if (!"REFERENCEDOCUMENTSLIST_ITEM".equals(item.name())
            || !(CadsrXmlReader.PREFERRED_QUESTION_TEXT.equals(kind)
            || CadsrXmlReader.ALTERNATE_QUESTION_TEXT.equals(kind))
            || restrictions(item, Set.of("DocumentType", "DocumentText", "Name", "Language")) != null) {
          return "Unreviewed reference document";
        }
      }
    }
    String warning = unexpected(cde);
    if (warning != null) return warning;
    XmlNode values = domain.child("PermissibleValues");
    if (values != null && !values.children().isEmpty()) return "Unexpected permissible values";
    String problem = restrictions(domain, DOMAIN_METADATA);
    return problem != null ? problem : restrictions(cde, CDE_METADATA);
  }

  private static @Nullable String restrictions(XmlNode root, Set<String> metadata) {
    if (root.isNullMarked() || !String.valueOf(root.rawText()).isBlank()) return root.name();
    Set<String> seen = new HashSet<>();
    for (XmlNode child : root.children()) {
      if (!seen.add(child.name())) return "Ambiguous " + child.name();
      if (!metadata.contains(child.name()) && !empty(child)) return "Review " + child.name();
    }
    return null;
  }

  // Metadata can carry a missing-value convention even when all scalar bounds are absent.
  private static final Pattern UNCERTAIN = Pattern.compile(
      "unknown|not assessed|not applicable|refused|missing|not recorded|null.?flavo[u]?r|default value|array",
      Pattern.CASE_INSENSITIVE);

  private static final Pattern RULE = Pattern.compile(
      "default|pattern|regex|dependency|dependent|missing|nullflavo[u]?r|valuemeaning|restriction|constraint",
      Pattern.CASE_INSENSITIVE);

  private static @Nullable String unexpected(XmlNode node) {
    if (node.needsReview() || RULE.matcher(node.name()).find()
        || UNCERTAIN.matcher(String.valueOf(node.rawText())).find()) {
      return "Review content or attributes of " + node.name();
    }
    for (XmlNode child : node.children()) {
      String problem = unexpected(child);
      if (problem != null) return problem;
    }
    return null;
  }

  private static boolean empty(XmlNode node) {
    return (node.isNullMarked() || String.valueOf(node.rawText()).isBlank())
        && node.children().stream().allMatch(BooleanReview::empty);
  }

  public static @Nullable String problem(SourceValueDomain domain) {
    String type = domain.datatype();
    if (type == null || !CadsrConstants.BOOLEAN_LIST.contains(type)) return "Unrecognized Boolean spelling";
    if (CadsrConstants.ISO21090BLV1.equals(type)) return "ISO null flavors require review";
    if (!reviewed(domain.publicId(), domain.version(), type) || !"RELEASED".equals(domain.workflowStatus())
        || !"caCORE".equals(domain.contextName()) || !type.equals(domain.longName())
        || !type.equals(domain.preferredName())
        || !"Generic value domain for a primitive java datatype that is a Boolean value (true or false)."
            .equals(domain.preferredDefinition())) {
      return "Unreviewed domain revision or primitive definition";
    }
    if (!domain.permissibleValues().isEmpty() || domain.unitOfMeasure() != null || domain.displayFormat() != null
        || domain.minimumLength() != null || domain.maximumLength() != null || domain.minimumValue() != null
        || domain.maximumValue() != null || domain.decimalPlace() != null) return "Restricted primitive";
    return domain.booleanReviewProblem();
  }
}
