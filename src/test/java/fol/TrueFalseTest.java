package fol;

import org.junit.Test;
import mpvcensor.fol.False;
import mpvcensor.fol.True;

import static util.TestUtils.testEquality;
import static util.TestUtils.testInequality;

public class TrueFalseTest {
	
	@Test
	public void equalityTest() {
		testInequality(True.getInstance(), False.getInstance());
		testEquality(True.getInstance().negate(), False.getInstance());
		testEquality(True.getInstance(), False.getInstance().negate());
	}
}
