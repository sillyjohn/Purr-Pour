import express, { type Express } from "express";
import cors from "cors";
import pinoHttp from "pino-http";
import router from "./routes";
import { logger } from "./lib/logger";
import { clerkMiddleware } from "@clerk/express";
import { publishableKeyFromHost } from "@clerk/shared/keys";
import {
  CLERK_PROXY_PATH,
  clerkProxyMiddleware,
  getClerkProxyHost,
  getTrustedOrigins,
  isClerkConfigured,
  isClerkProxyEnabled,
} from "./middlewares/clerkProxyMiddleware";
import { coffeeCookieParser, coffeeGateway, coffeeIdentity } from "./middlewares/coffeeGateway";

const app: Express = express();

app.use(
  pinoHttp({
    logger,
    serializers: {
      req(req) {
        return {
          id: req.id,
          method: req.method,
          url: req.url?.split("?")[0],
        };
      },
      res(res) {
        return {
          statusCode: res.statusCode,
        };
      },
    },
  }),
);
app.set("trust proxy", 1);
app.use(CLERK_PROXY_PATH, clerkProxyMiddleware());
app.use(cors({ credentials: true, origin: false }));
app.use(express.json({ limit: "32kb" }));
app.use(express.urlencoded({ extended: true }));
app.use(coffeeCookieParser);
if (isClerkConfigured()) {
  const authorizedParties = getTrustedOrigins();
  if (isClerkProxyEnabled()) {
    app.use(
      clerkMiddleware((req) => ({
        publishableKey: publishableKeyFromHost(
          getClerkProxyHost(req) ?? "",
          process.env.CLERK_PUBLISHABLE_KEY,
        ),
        ...(authorizedParties.length ? { authorizedParties } : {}),
      })),
    );
  } else {
    app.use(
      clerkMiddleware({
        publishableKey: process.env.CLERK_PUBLISHABLE_KEY,
        ...(authorizedParties.length ? { authorizedParties } : {}),
      }),
    );
  }
}

app.use("/api", router);
app.use("/api", coffeeIdentity, coffeeGateway);

export default app;
