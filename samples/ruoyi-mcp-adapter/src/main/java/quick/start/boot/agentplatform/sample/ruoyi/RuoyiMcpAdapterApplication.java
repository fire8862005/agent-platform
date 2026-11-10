package quick.start.boot.agentplatform.sample.ruoyi;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** 独立部署的业务协议适配入口；RuoYi 保留自己的认证、权限和数据范围检查。 */
@SpringBootApplication
public class RuoyiMcpAdapterApplication {

    public static void main(String[] args) {
        SpringApplication.run(RuoyiMcpAdapterApplication.class, args);
    }

}
