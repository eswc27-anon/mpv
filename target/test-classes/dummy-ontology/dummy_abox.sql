CREATE DATABASE dummy_abox;
USE dummy_abox;

CREATE TABLE A (obj VARCHAR(100));
CREATE TABLE B (obj VARCHAR(100));
CREATE TABLE C (obj VARCHAR(100));
CREATE TABLE D (obj VARCHAR(100));
CREATE TABLE E (obj VARCHAR(100));
CREATE TABLE F (obj VARCHAR(100));

CREATE TABLE R (obj1 VARCHAR(100), obj2 VARCHAR(100));
CREATE TABLE S (obj1 VARCHAR(100), obj2 VARCHAR(100));
CREATE TABLE T (obj1 VARCHAR(100), obj2 VARCHAR(100));

CREATE TABLE J (obj1 VARCHAR(100), obj2 int);
CREATE TABLE K (obj1 VARCHAR(100), obj2 int);
CREATE TABLE L (obj1 VARCHAR(100), obj2 int);

INSERT INTO A (obj) VALUES
    ("http://example.org/my-ontology#a"),
    ("http://example.org/my-ontology#b"),
    ("http://example.org/my-ontology#c"),
    ("http://example.org/my-ontology#d"),
    ("http://example.org/my-ontology#e");

INSERT INTO B (obj) VALUES
    ("http://example.org/my-ontology#d"),
    ("http://example.org/my-ontology#e"),
    ("http://example.org/my-ontology#f"),
    ("http://example.org/my-ontology#g"),
    ("http://example.org/my-ontology#h");

INSERT INTO C (obj) VALUES
    ("http://example.org/my-ontology#i"),
    ("http://example.org/my-ontology#j"),
    ("http://example.org/my-ontology#k");

INSERT INTO D (obj) VALUES
    ("http://example.org/my-ontology#k"),
    ("http://example.org/my-ontology#l"),
    ("http://example.org/my-ontology#m");

INSERT INTO E (obj) VALUES
    ("http://example.org/my-ontology#a"),
    ("http://example.org/my-ontology#k"),
    ("http://example.org/my-ontology#n");

INSERT INTO R (obj1, obj2) VALUES
    ("http://example.org/my-ontology#a", "http://example.org/my-ontology#b"),
    ("http://example.org/my-ontology#i", "http://example.org/my-ontology#c"),
    ("http://example.org/my-ontology#c", "http://example.org/my-ontology#d"),
    ("http://example.org/my-ontology#a", "http://example.org/my-ontology#d"),
    ("http://example.org/my-ontology#n", "http://example.org/my-ontology#n"),
    ("http://example.org/my-ontology#p", "http://example.org/my-ontology#w");

INSERT INTO S (obj1, obj2) VALUES
    ("http://example.org/my-ontology#a", "http://example.org/my-ontology#y"),
    ("http://example.org/my-ontology#g", "http://example.org/my-ontology#h"),
    ("http://example.org/my-ontology#c", "http://example.org/my-ontology#a"),
    ("http://example.org/my-ontology#j", "http://example.org/my-ontology#a"),
    ("http://example.org/my-ontology#b", "http://example.org/my-ontology#u"),
    ("http://example.org/my-ontology#x", "http://example.org/my-ontology#e");

INSERT INTO T (obj1, obj2) VALUES
    ("http://example.org/my-ontology#i", "http://example.org/my-ontology#j"),
    ("http://example.org/my-ontology#i", "http://example.org/my-ontology#h"),
    ("http://example.org/my-ontology#i", "http://example.org/my-ontology#z"),
    ("http://example.org/my-ontology#a", "http://example.org/my-ontology#k"),
    ("http://example.org/my-ontology#d", "http://example.org/my-ontology#m"),
    ("http://example.org/my-ontology#f", "http://example.org/my-ontology#l");

INSERT INTO J (obj1, obj2) VALUES
    ("http://example.org/my-ontology#a", 1),
    ("http://example.org/my-ontology#i", 1),
    ("http://example.org/my-ontology#i", 2),
    ("http://example.org/my-ontology#i", 3),
    ("http://example.org/my-ontology#a", 4),
    ("http://example.org/my-ontology#n", 4),
    ("http://example.org/my-ontology#d", 5),
    ("http://example.org/my-ontology#f", 6);

INSERT INTO K (obj1, obj2) VALUES
    ("http://example.org/my-ontology#a", 1),
    ("http://example.org/my-ontology#b", 2),
    ("http://example.org/my-ontology#c", 4),
    ("http://example.org/my-ontology#g", 3),
    ("http://example.org/my-ontology#f", 3),
    ("http://example.org/my-ontology#d", 7),
    ("http://example.org/my-ontology#e", 7),
    ("http://example.org/my-ontology#f", 8);

INSERT INTO L (obj1, obj2) VALUES
    ("http://example.org/my-ontology#a", 1),
    ("http://example.org/my-ontology#d", 3),
    ("http://example.org/my-ontology#g", 4),
    ("http://example.org/my-ontology#h", 7),
    ("http://example.org/my-ontology#m", 8),
    ("http://example.org/my-ontology#n", 9),
    ("http://example.org/my-ontology#x", 5),
    ("http://example.org/my-ontology#w", 10);
