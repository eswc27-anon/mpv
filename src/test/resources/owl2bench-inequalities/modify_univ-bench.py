import re
import random
import argparse
from pathlib import Path


# CONFIG
FILES = [
    "UNIV-BENCH-OWL2QL.owl",
    "OWL2QL-1.owl",
    "OWL2QL-5.owl",
    "OWL2QL-10.owl",
    "OWL2QL-20.owl",
    "OWL2QL-25.owl",
    "OWL2QL-50.owl",
]

NS = "http://benchmark/OWL2Bench#"
XSD = "http://www.w3.org/2001/XMLSchema#"

# --- hasAge -> hasBirthYear ---
OLD_AGE_PROPERTY = "hasAge"
NEW_AGE_PROPERTY = "hasBirthYear"
YEAR_MIN, YEAR_MAX = 1960, 2009

# --- new hasJobGrade property (domain: SupportingStaff) ---
JOB_GRADE_PROPERTY = "hasJobGrade"
JOB_GRADE_DOMAIN = "SupportingStaff"
JOB_GRADE_MIN, JOB_GRADE_MAX = 1, 5

# SupportingStaff is a derived classes (it does not compare as rdf:type in the ABox)
# The individuals can be identified by the object properties that link them ti their department/university.
STAFF_MARKER_PROPERTIES = [
    "isClericalStaffOf",
    "isOtherStaffOf",
    "isSystemStaffOf",
    "isSupportingStaffOf",
]

# --- new hasGivenConsent property (domain: Student) ---
CONSENT_PROPERTY = "hasGivenConsent"
CONSENT_DOMAIN = "Student"
CONSENT_VALUES = ["none", "minimal", "partial", "total"]
CONSENT_RATE = 0.95

STUDENT_MARKER_PROPERTIES = ["enrollIn"] # Student: Person AND EXIST enrollIn.Department

RANDOM_SEED = 42
#--------------------------------------

# It matches an entire assertion line, e.g.:
# <hasAge rdf:datatype="http://www.w3.org/2001/XMLSchema#string">x</hasAge>
# Group 1 catches the leading indentation. so it can be preserved in the replacement.
ASSERTION_RE = re.compile(
    r'^(\s*)<' + OLD_AGE_PROPERTY +
    r' rdf:datatype="' + re.escape(XSD) + r'string">[^<]*</' +
    OLD_AGE_PROPERTY + r'>\s*$'
)
HASAGE_DECLARATION_OPEN = f'<owl:DatatypeProperty rdf:about="{NS}{OLD_AGE_PROPERTY}">'
DECL_CLOSE_LINE = "</owl:DatatypeProperty>"


# It avoids buffering individuals with no properties
INDIVIDUAL_OPEN_RE = re.compile(r'^\s*<owl:NamedIndividual rdf:about="[^"]+">\s*$')
INDIVIDUAL_CLOSE_LINE = "</owl:NamedIndividual>"

NEW_JOBGRADE_DECL_BLOCK = (
    f'    \n\n\n'
    f'    <!-- {NS}{JOB_GRADE_PROPERTY} -->\n\n'
    f'    <owl:DatatypeProperty rdf:about="{NS}{JOB_GRADE_PROPERTY}">\n'
    f'        <rdfs:domain rdf:resource="{NS}{JOB_GRADE_DOMAIN}"/>\n'
    f'        <rdfs:range rdf:resource="{XSD}integer"/>\n'
    f'    </owl:DatatypeProperty>\n'
)

NEW_CONSENT_DECL_BLOCK = (
    f'    \n\n\n'
    f'    <!-- {NS}{CONSENT_PROPERTY} -->\n\n'
    f'    <owl:DatatypeProperty rdf:about="{NS}{CONSENT_PROPERTY}">\n'
    f'        <rdfs:domain rdf:resource="{NS}{CONSENT_DOMAIN}"/>\n'
    f'        <rdfs:range rdf:resource="{XSD}string"/>\n'
    f'    </owl:DatatypeProperty>\n'
)

def random_birth_year(rng: random.Random):
    # uniform distribution on the defined interval
    return rng.randint(YEAR_MIN, YEAR_MAX)

def random_job_grade(rng: random.Random):
    return rng.randint(JOB_GRADE_MIN, JOB_GRADE_MAX)

def random_consent(rng: random.Random):
    return rng.choice(CONSENT_VALUES)             

def process_file(input_path: Path, output_path: Path, rng: random.Random):
    n_age_assertions = 0
    n_age_other = 0
    n_jobgrade_assertions = 0
    n_consent_assertions = 0

    in_hasage_decl = False
    individual_buffer = None  # lines for the buffered individual
    individual_is_support_staff = False
    individual_is_student = False

    with input_path.open("r", encoding="utf-8") as fin, output_path.open("w", encoding="utf-8") as fout:
        for line in fin:
            # ---- inside a block <owl:NamedIndividual> ... </owl:NamedIndividual> ----
            if individual_buffer is not None:
                if any(p in line for p in STAFF_MARKER_PROPERTIES):
                    individual_is_support_staff = True
                if any(p in line for p in STUDENT_MARKER_PROPERTIES):
                    individual_is_student = True

                m = ASSERTION_RE.match(line)
                if m:
                    indent = m.group(1)
                    year = random_birth_year(rng)
                    line = (f'{indent}<{NEW_AGE_PROPERTY} rdf:datatype="{XSD}integer">'
                            f'{year}</{NEW_AGE_PROPERTY}>\n')
                    n_age_assertions += 1

                individual_buffer.append(line)

                if line.strip() == INDIVIDUAL_CLOSE_LINE:
                    if individual_is_support_staff:
                        grade = random_job_grade(rng)
                        new_line = (f'        <{JOB_GRADE_PROPERTY} rdf:datatype="{XSD}integer">'
                                    f'{grade}</{JOB_GRADE_PROPERTY}>\n')
                        individual_buffer.insert(-1, new_line)  # insert before the closing tag
                        n_jobgrade_assertions += 1
                    if individual_is_student:
                        if rng.random() < CONSENT_RATE:
                            consent = random_consent(rng)
                            new_line = (f'        <{CONSENT_PROPERTY} rdf:datatype="{XSD}string">'
                                        f'{consent}</{CONSENT_PROPERTY}>\n')
                            individual_buffer.insert(-1, new_line)
                            n_consent_assertions +=1

                    fout.writelines(individual_buffer)
                    individual_buffer = None
                    individual_is_support_staff = False
                continue

            # --- beginning of a new individual: start buffering ----
            if INDIVIDUAL_OPEN_RE.match(line):
                individual_buffer = [line]
                individual_is_support_staff = False
                individual_is_student = False
                continue

            # --- outside of an individual ----
            if HASAGE_DECLARATION_OPEN in line:
                in_hasage_decl = True
                fout.write(line.replace(OLD_AGE_PROPERTY, NEW_AGE_PROPERTY))
                continue

            if in_hasage_decl and line.strip() == DECL_CLOSE_LINE:
                fout.write(f'        <rdfs:range rdf:resource="{XSD}integer"/>\n')
                fout.write(line)
                fout.write(NEW_JOBGRADE_DECL_BLOCK)
                fout.write(NEW_CONSENT_DECL_BLOCK)
                in_hasage_decl = False
                continue

            if OLD_AGE_PROPERTY in line:
                fout.write(line.replace(OLD_AGE_PROPERTY, NEW_AGE_PROPERTY))
                n_age_other += 1
                continue

            fout.write(line)

        # safety net: truncated file with an open individual block never closed
        if individual_buffer is not None:
            fout.writelines(individual_buffer)

    return n_age_assertions, n_age_other, n_jobgrade_assertions, n_consent_assertions

def main():
    parser = argparse.ArgumentParser(description="Modify OWL2Bench files.")
    parser.add_argument("--input-dir", required=True, type=Path, help= "Directory containing the input OWL files")
    parser.add_argument("--output-dir", required=True, type=Path, help= "Directory for the output OWL files")
    parser.add_argument("--owl2ql-file", required=True, type=Path, help= "Path to the OWL2QL file")

    args = parser.parse_args() 
    input_dir = args.input_dir
    output_dir = args.output_dir
    owl2ql_file = args.owl2ql_file

    rng = random.Random(RANDOM_SEED)
    output_dir.mkdir(parents=True, exist_ok=True)
    for filename in FILES:
        if filename =="UNIV-BENCH-OWL2QL.owl":
            in_path = owl2ql_file
        else:
            in_path = input_dir / filename
        out_path = output_dir / filename
        if not in_path.exists():
            print(f"[SKIP] {filename} not found in {input_dir}")
            continue
        n_age, n_other, n_grade, n_consent = process_file(in_path, out_path, rng)
        print(f"{filename}: {n_age} converted assertions from hasAge to BIRTH YEAR, "
              f"{n_other} other occurrencies renamed (declaration/comment)"
              f"\n{n_grade} new JOBGRADE assertions added"
              f"\n{n_consent} new CONSENT assertions added")

if __name__ == "__main__":
    main()