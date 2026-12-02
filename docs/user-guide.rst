GNMI use-case example
========================================

This example shows gNMI south-bound interface utilized with RESTCONF north-bound interface to manage gNMI
devices on the network. The controller is deployed using an OSGi (Karaf) container. It is capable to connect
to gNMI devices and expose connected devices over RESTCONF north-bound APIs. In this example the gNMI
simulator is started as gNMI target and all operations are performed on this device.

The example is pre-prepared with ``Openconfig YANG models`` which can be found in
``/models/openconfig-models/src/main/yang>``. These models are used by both the gNMI Karaf feature and the
gNMI device simulator. Device has already preconfigured state data specified in ``initialStateJsonData.json``
JSON file and initial config data in ``initialConfigJsonData.json`` which can be found in
``/modules/gnmi-device-simulator/src/main/resources/simulator-data``. To communicate with gNMI device it is
required to use TLS communication with certificates and username and password authorization.

This example starts:

* **OpenDaylight/Karaf Distribution** containing:

* ``gNMI feature``.

* ``gNMI device simulator``.


Prerequisites
-------------

In order to build and start and run this example locally, you need:

* Java 21 or later
* Maven 3.9.9 or later
* Bruno/Postman or curl
* Linux-based system with bash

RESTCONF endpoints
------------------

With NETCONF 12.0.0, Netty RESTCONF is the default endpoint. The curl examples below
and the accompanying ``bruno-collection.json`` collection use this endpoint:

* Data resources: ``http://<controller-ip>:8182/restconf/data/...``
* RPC operations: ``http://<controller-ip>:8182/restconf/operations/...``

Replace ``<controller-ip>`` with the controller's address. The examples use
``127.0.0.1`` or ``localhost`` for a local controller.

The JAX-RS RESTCONF endpoint at ``http://<controller-ip>:8181/rests`` is deprecated
and retained for legacy use. Use the Netty endpoint for new integrations. To migrate
existing requests, replace ``:8181/rests/`` with ``:8182/restconf/``, preserving the
resource paths and query parameters.

How to run use-case
-------------------

This example shows how to start the Karaf distribution with the gNMI feature and the ``gNMI simulator`` app.
Next step describes how to perform basic CRUD operations on the gNMI device using RESTCONF.

Clone gnmi repository and build it with maven.

.. code-block:: bash

   mvn clean install

Start the Controller (Karaf)
^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Navigate to the karaf distribution folder (built from the root pom) and start the container.

1. Go to the karaf target directory:

.. code-block:: bash

   cd karaf/target/assembly/bin

2. Start Karaf:

.. code-block:: bash

   ./karaf

3. Once the Karaf console starts, install the gNMI feature:

.. code-block:: bash

   feature:install odl-gnmi-all

*Note: The RESTCONF and NETCONF features should be installed automatically as dependencies.*

**Bruno/Postman collection:**
A ready-to-use API collection is available in the ``bruno-collection.json`` file. You can import this file
directly into the Bruno/Postman API client to execute the requests described below.

Start gNMI device simulator
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Open a new terminal window, navigate back to the ``modules/gnmi-device-simulator`` folder, and start the
simulator.

Start the application with pre-prepared configuration ``simulator_config.json`` which can be found in
``/modules/gnmi-device-simulator/src/main/resources/simulator-data/simulator_config.json>``:

.. code-block:: bash

   java -jar target/gnmi-device-simulator-5.0.0-SNAPSHOT.jar -c src/main/resources/simulator-data/simulator_config.json

Add client certificates  gNMI keystore
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Certificates used in this example can be found here
``/modules/gnmi-device-simulator/src/main/resources/certs>``. Only the client certificates are added to
keystore with RPC. This RPC stores certificates in configuration data-store and encrypt their private key
and passphrase. Adding required certificates for gNMI device to gNMI application is performed by postman
request ``'Add Keystore'``.

.. code-block:: bash

   curl --request POST 'http://127.0.0.1:8182/restconf/operations/gnmi-certificate-storage:add-keystore-certificate' \
   -u admin:admin \
   --header 'Content-Type: application/json' \
   --data-raw "{
       \"input\": {
           \"keystore-id\": \"keystore-id-1\",
           \"ca-certificate\": \"$(cat src/main/resources/certs/ca.crt)\",
           \"client-key\": \"$(cat src/main/resources/certs/client.key)\",
           \"client-cert\": \"$(cat src/main/resources/certs/client.crt)\",
           \"passphrase\": \"\"
       }
   }"

Connect simulator to controller
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

Simulated gNMI device can be connected with ``'Connect device'`` request.

.. code-block:: bash

   curl --request PUT 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator' \
   -u admin:admin \
   --header 'Content-Type: application/json' \
   --data-raw '{
       "node": [
           {
               "node-id": "gnmi-simulator",
               "connection-parameters": {
                   "host": "127.0.0.1",
                   "port": 10161,
                   "keystore-id": "keystore-id-1",
                   "credentials": {
                       "username": "admin",
                       "password": "admin"
                   }
               },
               "extensions-parameters": {
                   "gnmi-parameters": {
                       "use-model-name-prefix": true
                   }
               }
           }
       ]
   }'

Device state can be also checked by request ``'Get gnmi-simulator node'``. In the section
``gnmi-topology:node-state`` of response, current state of device or information about occurred errors can
be found. If the device is connected, then the ``node-status`` property will contain the value ``READY``,
in the response.

.. code-block:: bash

   curl --request GET 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator?content=nonconfig' \
   -u admin:admin

Read configuration from device
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

The ``'Get*'`` requests show how to obtain information from controller, e.g. to get authentication
information:

.. code-block:: bash

   curl --request GET 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator/yang-ext:mount/openconfig-system:system/aaa/authentication' \
   -u admin:admin

Write configuration to device
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

To write authentication information the PUT request ``'Put Authentication config'`` can be used.

.. code-block:: bash

   curl --request PUT 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator/yang-ext:mount/openconfig-system:system/aaa/authentication' \
   -u admin:admin \
   --header 'Content-Type: application/json' \
   --data-raw '{
       "openconfig-system:authentication": {
           "config": {
               "authentication-method": [
                   "openconfig-aaa-types:TACACS_ALL"
               ]
           }
       }
   }'

This request replaces data in ``authentication/config`` container, remove the ``admin-user`` container and
add new container ``state``. All request setting the specific information on gNMI simulator are applying
into CONFIGURATION datastore. To view and check changed configuration, the ``'Get Authentication from
CONFIG'`` request is located in postman collection.

.. code-block:: bash

   curl --request GET 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator/yang-ext:mount/openconfig-system:system/aaa/authentication?content=config' \
   -u admin:admin

To view actual running configuration of device, it is required to sent request with ``?content=nonconfig``
parameter at the end of the URL or execute request from postman collection
``'Get Authentication from STATE'``.

.. code-block:: bash

   curl --request GET 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator/yang-ext:mount/openconfig-system:system/aaa/authentication?content=nonconfig' \
   -u admin:admin

Update configuration on device
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

To update data, the example request ``'Update config data'`` can be used. This request append new type to
config authentication-method.

.. code-block:: bash

   curl --request PATCH 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator/yang-ext:mount/openconfig-system:system/aaa/authentication/config' \
   -u admin:admin \
   --header 'Content-Type: application/json' \
   --data-raw '{
       "openconfig-system:config": {
           "authentication-method": [
               "openconfig-aaa-types:RADIUS_ALL"
           ]
       }
   }'

To validate request send GET request ``'Get Authentication from CONFIG'``.

.. code-block:: bash

   curl --request GET 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator/yang-ext:mount/openconfig-system:system/aaa/authentication?content=config' \
   -u admin:admin

Delete configuration from device
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

For deleting ``config`` container send request ``'Delete authentication config'``.

.. code-block:: bash

   curl --location --request DELETE 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator/yang-ext:mount/openconfig-system:system/aaa/authentication/config' \
   -u admin:admin

To validate request send GET request ``'Get Authentication from CONFIG'``.

.. code-block:: bash

   curl --request GET 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator/yang-ext:mount/openconfig-system:system/aaa/authentication?content=config' \
   -u admin:admin

Disconnect the device from controller
^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

When is required restart of connection or removal of device, just send request ``'Remove device'``.

.. code-block:: bash

   curl --request DELETE 'http://127.0.0.1:8182/restconf/data/network-topology:network-topology/topology=gnmi-topology/node=gnmi-simulator' \
   -u admin:admin

For restarting connection it is required to send request ``'Connect device'``.

YANG model versions
-------------------

When a device reports a model version that is not stored exactly, the controller uses the closest stored version
that is backwards compatible with it. For a semantic version that is the same major version and not lower, for a
revision date a revision that is not older. A model reported without a version uses the highest stored version.

Since gNMI 5.0.0 a model is no longer used if no stored version is compatible, e.g. when a device reports
openconfig-interfaces 2.6.0 or 3.0.0 while only the bundled 2.5.0 is stored. The device then fails to connect, and
the connection failure reason lists the missing models. To connect such a device, either

- upload the model in the version the device reports with the ``upload-yang-model`` RPC of ``gnmi-yang-storage``, or
- force the capabilities of the node to stored versions with the ``force-capability`` list of
  ``gnmi-force-capabilities`` in its ``extensions-parameters``.

A model uploaded with ``upload-yang-model`` is used for devices that connect shortly after the upload completes, on
every cluster member, including devices that reported the same models before. The controller picks up the upload
asynchronously, so a device that connects while the upload is being processed, or right after it, may still get the
previously selected models. A device that is already connected keeps the models it was connected with until the
``connection-parameters`` or ``extensions-parameters`` of its node change, or the node is removed and created again.
Until then the controller holds the schema of such a device in addition to the one built for devices that connect
after the upload. Only these devices are affected:

- devices whose models use the uploaded model,
- devices whose models use another version of it selected by comparing its stored versions, e.g. because the device
  reports no version of it or a version that is not stored,
- devices whose models looked for it because it was missing,
- devices that connect while a model change is being processed.

Storing a model again with the same body affects no device, nor does storing another version of a model that a device
uses in exactly the version it reports.
A device whose ``node-status`` is ``FAILURE``, e.g. because of missing models, is not retried, so after the upload
change its ``connection-parameters`` or ``extensions-parameters``, or remove the node and create it again.
