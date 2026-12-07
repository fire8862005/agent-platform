package quick.start.boot.mdsassistant;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.Comparator;
import org.junit.jupiter.api.Test;
public class AuthorizationContractRunner {
    public static void main(String[] args) throws Exception {
        boolean failed = false;
        var methods = MdsQueryAuthorizationTest.class.getDeclaredMethods();
        Arrays.sort(methods, Comparator.comparing(java.lang.reflect.Method::getName));
        for (var method : methods) {
            if (!method.isAnnotationPresent(Test.class)) continue;
            try {
                method.invoke(new MdsQueryAuthorizationTest());
                System.out.println("CONTRACT\t" + method.getName() + "\tPASS");
            } catch (InvocationTargetException error) {
                failed = true;
                System.out.println("CONTRACT\t" + method.getName() + "\tFAIL\t" + error.getCause().getClass().getName());
            }
        }
        if (failed) System.exit(1);
    }
}
